package com.terantic.mnapfixes.search;

import java.util.Iterator;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.config.MnapConfig;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.TheEndBiomeSource;

// Vanilla's biome search (BiomeSource.findClosestBiome3d) cut into steps: the same spiral,
// the same heights, and the same check per column for the same answer.
// Used by the compass and the ritual for biomes; in "New Generation Only" a match must also pass BiomePatchCheck.
public class BiomeSearchJob implements PacedSearch {

    private final ServerLevel level;
    private final BlockPos origin;
    // Blocks between neighbouring columns.
    private final int horizontalStep;
    private final BiomeSource source;
    private final Climate.Sampler sampler;
    // The biomes this level can generate that pass the caller's test.
    private final Set<Holder<Biome>> targets;
    // The sample heights in each column, nearest the origin's Y first.
    private final int[] heights;
    // Column offsets, in units of horizontalStep, spiralling out from the origin: vanilla's own iterator.
    private final Iterator<BlockPos.MutableBlockPos> spiral;
    // "New Generation Only": the test for each matching column; null in normal mode.
    private final BiomePatchCheck check;

    private PacedSearch.Status status = PacedSearch.Status.RUNNING;
    private BlockPos result;
    // Columns checked so far, and the spiral's last ring (radius / horizontalStep).
    private int columns;
    private int maxRing;
    private int steps;
    private long workNanos;
    private long longestStepNanos;
    private Holder<Biome> found;

    // Why the engine can't take a biome search in this level, or null if it can.  Only on the server thread, and
    // only for exactly these two biome source classes (multi-noise, and the End's), which run BiomeSource's own
    // spiral unchanged.  Anything else, such as a subclass or a modded source that may search its own way, stays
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

    // Normal mode: exactly vanilla's search.
    public BiomeSearchJob(ServerLevel level, Predicate<Holder<Biome>> biome, BlockPos origin,
            int radius, int horizontalStep, int verticalStep) {
        this(level, biome, origin, radius, horizontalStep, verticalStep, false);
    }

    // newOnly: a matching column counts only when BiomePatchCheck finds it new.
    public BiomeSearchJob(ServerLevel level, Predicate<Holder<Biome>> biome, BlockPos origin,
            int radius, int horizontalStep, int verticalStep, boolean newOnly) {
        this.level = level;
        this.origin = origin.immutable();
        this.horizontalStep = horizontalStep;
        // Where ServerLevel.findClosestBiome3d gets them.
        this.source = level.getChunkSource().getGenerator().getBiomeSource();
        this.sampler = level.getChunkSource().randomState().sampler();
        // Vanilla's setup, before its loop.
        this.targets = source.possibleBiomes().stream().filter(biome).collect(Collectors.toUnmodifiableSet());
        this.heights = Mth.outFromOrigin(origin.getY(), level.getMinBuildHeight() + 1,
            level.getMaxBuildHeight(), verticalStep).toArray();
        this.maxRing = Math.floorDiv(radius, horizontalStep);
        this.spiral = BlockPos.spiralAround(BlockPos.ZERO, maxRing,
            Direction.EAST, Direction.SOUTH).iterator();
        this.check = newOnly
            ? new BiomePatchCheck(level, source, sampler, targets, MnapConfig.biomeNewRadiusChunks()) : null;
        if (targets.isEmpty()) {
            // Vanilla returns null here without searching: You're not going to find Plains in The End.
            status = PacedSearch.Status.NOT_FOUND;
        }
    }

    // Check columns until the budget is spent or the search ends.  At least one column per call.
    public PacedSearch.Status step(long budgetNanos) {
        long start = System.nanoTime();
        try {
            while (status == PacedSearch.Status.RUNNING) {
                if (!spiral.hasNext()) {
                    status = PacedSearch.Status.NOT_FOUND;
                } else {
                    checkColumn(spiral.next());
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

    // Vanilla's loop body for one column: the first matching height wins.  In new-only mode that height must
    // also be new; if it isn't, the column is rejected and the search goes on with the next one.
    private void checkColumn(BlockPos offset) {
        columns++;
        int x = origin.getX() + offset.getX() * horizontalStep;
        int z = origin.getZ() + offset.getZ() * horizontalStep;
        int quartX = QuartPos.fromBlock(x);
        int quartZ = QuartPos.fromBlock(z);
        for (int y : heights) {
            Holder<Biome> holder = source.getNoiseBiome(quartX, QuartPos.fromBlock(y), quartZ, sampler);
            if (targets.contains(holder)) {
                BlockPos pos = new BlockPos(x, y, z);
                if (check != null && !check.isNew(pos)) {
                    return;
                }
                result = pos;
                found = holder;
                status = PacedSearch.Status.FOUND;
                return;
            }
        }
    }

    public void giveUp() {
        if (status == PacedSearch.Status.RUNNING) {
            status = PacedSearch.Status.GAVE_UP;
        }
    }

    // Continue a search saved after 'checked' columns: step the spiral past them without sampling
    // (they were all checked, with no match), and carry the saved step count over.  Call before the first step.
    public void resume(int checked, int savedSteps) {
        while (columns < checked && spiral.hasNext()) {
            spiral.next();
            columns++;
        }
        steps = savedSteps;
    }

    public ServerLevel level() {
        return level;
    }

    public PacedSearch.Status status() {
        return status;
    }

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

    // Where the search started; LocateHandoff matches on it.
    public BlockPos origin() {
        return origin;
    }

    // The biome at the result (what vanilla returns beside the position); null unless FOUND.
    public Holder<Biome> foundBiome() {
        return found;
    }

    // How far out the search has got: the ring of the last column checked, over the last ring.
    // Ring k ends at column (2k + 1)^2, so the ring of column n is the ceiling of (sqrt(n) - 1) / 2.
    public double progress() {
        int ring = (int) Math.ceil((Math.sqrt(columns) - 1) / 2);
        return (double) ring / Math.max(1, maxRing);
    }

    // True in "New Generation Only".
    public boolean newOnly() {
        return check != null;
    }

    // The new-only check's counters for the logs, or "normal mode".
    public String checkSummary() {
        return check == null ? "normal mode" : check.summary();
    }
}
