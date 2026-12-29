package com.terantic.mnapfixes.search;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.config.MnapConfig;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.TheEndBiomeSource;

// MnA's biome search (WorldUtils$BiomeSearch) cut into steps: the same columns, the same heights, and the same choice
// between the matches of a ring.  A match counts only when BiomePatchCheck finds it new.
public class BiomeSearchJob implements PacedSearch {

    private final BlockPos origin;
    // Blocks between neighbouring columns.
    private final int horizontalStep;
    private final BiomeSource source;
    private final Climate.Sampler sampler;
    // The biomes this level can generate that pass the caller's test.
    private final Set<Holder<Biome>> targets;
    // The sample heights in each column, nearest the origin's Y first.
    private final int[] heights;
    // The column offsets still to check, in units of horizontalStep.
    private final Iterator<BlockPos> offsets;
    // The "New Generation Only" test for each matching column.
    private final BiomePatchCheck check;

    private PacedSearch.Status status = PacedSearch.Status.RUNNING;
    private BlockPos result;
    // Columns checked so far.
    private int columns;
    private int steps;
    private long workNanos;
    private long longestStepNanos;

    // Why this search can't run in this level, or null if it can.  Only on the server thread, and only for exactly
    // these two biome source classes (multi-noise, and the End's), the ones it was checked with.  Any other stays
    // with MnA.
    public static String refusal(ServerLevel level) {
        if (!level.getServer().isSameThread()) {
            return "not on the server thread";
        }
        Class<?> type = level.getChunkSource().getGenerator().getBiomeSource().getClass();
        if (type != MultiNoiseBiomeSource.class && type != TheEndBiomeSource.class) {
            return "biome source " + type.getName();
        }
        return null;
    }

    public BiomeSearchJob(ServerLevel level, Predicate<Holder<Biome>> biome, BlockPos origin,
            int radius, int horizontalStep, int verticalStep) {
        this.origin = origin.immutable();
        this.horizontalStep = horizontalStep;
        // Where ServerLevel.findClosestBiome3d gets them.
        this.source = level.getChunkSource().getGenerator().getBiomeSource();
        this.sampler = level.getChunkSource().randomState().sampler();
        // Vanilla's setup, before its loop.
        this.targets = source.possibleBiomes().stream().filter(biome).collect(Collectors.toUnmodifiableSet());
        this.heights = Mth.outFromOrigin(origin.getY(), level.getMinBuildHeight() + 1,
            level.getMaxBuildHeight(), verticalStep).toArray();
        this.offsets = nearestFirst(radius / horizontalStep).iterator();
        this.check = new BiomePatchCheck(level, source, sampler, targets, MnapConfig.biomeNewRadiusChunks());
        if (targets.isEmpty()) {
            // Vanilla returns null here without searching: You're not going to find Plains in The End.
            status = PacedSearch.Status.NOT_FOUND;
        }
    }
    
    // Every column offset out to the last ring: ring by ring, and within a ring the nearest first.  So the first match
    // is the nearest one of its ring, the one MnA takes.  A ring is only built when the search gets there.
    static Iterable<BlockPos> nearestFirst(int lastRing) {
        return () -> IntStream.rangeClosed(0, lastRing).boxed().flatMap(ring -> ring(ring).stream()).iterator();
    }

    // The offsets of one square ring.  Equally near ones stay in MnA's order: along the north side, then east, south
    // and west.
    private static List<BlockPos> ring(int ring) {
        if (ring == 0) {
            return List.of(BlockPos.ZERO);
        }
        List<BlockPos> offsets = new ArrayList<>();
        for (int side = 0; side < 4; side++) {
            for (int along = -ring; along < ring; along++) {
                offsets.add(switch (side) {
                    case 0 -> new BlockPos(along, 0, -ring);
                    case 1 -> new BlockPos(ring, 0, along);
                    case 2 -> new BlockPos(-along, 0, ring);
                    default -> new BlockPos(-ring, 0, -along);
                });
            }
        }
        offsets.sort(Comparator.comparingDouble(offset -> offset.distSqr(BlockPos.ZERO)));
        return offsets;
    }

    // Check columns until the budget is spent or the search ends.  At least one column per call.
    public PacedSearch.Status step(long budgetNanos) {
        long start = System.nanoTime();
        try {
            while (status == PacedSearch.Status.RUNNING) {
                if (!offsets.hasNext()) {
                    status = PacedSearch.Status.NOT_FOUND;
                } else {
                    checkColumn(offsets.next());
                    if (System.nanoTime() - start >= budgetNanos) {
                        break;
                    }
                }
            }
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("BiomeSearchJob: search failed after {} columns", columns, e);
            status = PacedSearch.Status.FAILED;
        }
        long elapsed = System.nanoTime() - start;
        steps++;
        workNanos += elapsed;
        longestStepNanos = Math.max(longestStepNanos, elapsed);
        return status;
    }

    // One column: the first matching height wins.  That height must also be new; if it isn't,
    // the column is rejected and the search goes on with the next one.
    private void checkColumn(BlockPos offset) {
        columns++;
        int x = origin.getX() + offset.getX() * horizontalStep;
        int z = origin.getZ() + offset.getZ() * horizontalStep;
        int quartX = QuartPos.fromBlock(x);
        int quartZ = QuartPos.fromBlock(z);
        for (int y : heights) {
            if (targets.contains(source.getNoiseBiome(quartX, QuartPos.fromBlock(y), quartZ, sampler))) {
                BlockPos pos = new BlockPos(x, y, z);
                if (check.isNew(pos)) {
                    result = pos;
                    status = PacedSearch.Status.FOUND;
                }
                return;
            }
        }
    }

    public PacedSearch.Status status() {
        return status;
    }

    // The found position; null unless FOUND.
    public BlockPos result() {
        return result;
    }

    public int columns() {
        return columns;
    }

    public int steps() {
        return steps;
    }

    public long workNanos() {
        return workNanos;
    }

    public long longestStepNanos() {
        return longestStepNanos;
    }

    // The check's counters, for the logs.
    public String checkSummary() {
        return check.summary();
    }
}
