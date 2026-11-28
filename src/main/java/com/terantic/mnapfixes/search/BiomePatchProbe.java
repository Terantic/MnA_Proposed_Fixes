package com.terantic.mnapfixes.search;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import com.terantic.mnapfixes.MNapBase;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;

// Dev tool, read-only: the biome patch around a compass result.
// It measured what biome "New Generation Only" would cost before BiomePatchCheck was written, and stays as a
// cross-check: /mnapfixes biomenew walks MnA's spiral with it, and biomenewparity compares it with the real job.
public final class BiomePatchProbe {

    // How far the fill reaches from the result's chunk, in chunks (a 33 x 33 box).
    static final int RADIUS = 16;

    // The four neighbours of a chunk: east, west, south, north.
    private static final int[] STEP_X = { 1, -1, 0, 0 };
    private static final int[] STEP_Z = { 0, 0, 1, -1 };

    // The quart cells of a chunk to sample, per axis (a chunk is 4 x 4 cells of 4 blocks): all 16,
    // starting with cell 2, which holds the chunk's middle column.
    private static final int[] CELLS = { 2, 0, 1, 3 };

    // The walk's work cap: a dev walk still going after this long stops and says so.
    private static final long WALK_CAP_NANOS = 60_000_000_000L;

    // One fill's numbers.  firstFull is null when no patch chunk is full: the verdict is NEW.
    private record Fill(int chunks, int samples, long totalNanos, long testNanos, Map<String, Integer> fullBy,
            ChunkPos firstFull, int firstIndex) {}

    // A chunk at one quart height: the key for what a walk already knows there.
    private record Spot(ChunkPos chunk, int quartY) {}

    // Counters only, never read back: what a memory kept for one walk would already have known.  Every fill
    // still does all of its work, so no answer changes.  sampled and tested hold the chunk samples and full tests
    // seen so far; the known* fields count repeats, and changed counts repeated full tests whose answer differed.
    private static final class Memory {
        final Set<Spot> sampled = new HashSet<>();
        final Map<ChunkPos, Boolean> tested = new HashMap<>();
        int knownChunks;
        int knownSamples;
        long knownSampleNanos;
        int knownFull;
        int knownNotFull;
        long knownTestNanos;
        int changed;
    }

    // The walk's answer: its NEW column (null if none) and the summary line.
    public record Walk(BlockPos found, String summary) {}

    // MnA's biome spiral (columns 8 blocks apart, heights 64 apart outward from the origin's Y), with the
    // early-stopping patch test at each column's first matching height.  NOT NEW goes on to the next column; the
    // walk ends at the first NEW column, the radius, or the work cap.  Unpaced: dev single-player only.  Logs
    // each rejection decided past the column's own chunk (#1 in fill order) and returns the summary.  Server
    // thread only.  The summary's "rejection memory" counts what a memory of rejected (chunk, height) pairs would
    // have saved, and "chunk memory" a memory of chunk samples and full tests (BiomePatchCheck keeps both, except
    // not-full answers).
    public static Walk walk(ServerLevel level, Predicate<Holder<Biome>> biome, BlockPos origin, int radius) {
        long begin = System.nanoTime();
        BiomeSource source = level.getChunkSource().getGenerator().getBiomeSource();
        Climate.Sampler sampler = level.getChunkSource().randomState().sampler();
        // BiomeSearchJob's setup, with MnA's values (WorldUtils.locateBiome: 8 blocks across, 64 apart in height).
        Set<Holder<Biome>> targets = source.possibleBiomes().stream().filter(biome)
            .collect(Collectors.toUnmodifiableSet());
        int[] heights = Mth.outFromOrigin(origin.getY(), level.getMinBuildHeight() + 1,
            level.getMaxBuildHeight(), 64).toArray();

        int columns = 0;
        int matching = 0;
        int atFirst = 0;
        int deeper = 0;
        int samples = 0;
        int tests = 0;
        long fillNanos = 0;
        long longestNanos = 0;
        BlockPos longestAt = null;
        BlockPos found = null;
        Fill foundPatch = null;
        String end = "radius";
        Memory memory = new Memory();
        // Columns rejected so far, by chunk and matched height: the same pair always gets the same verdict.
        Set<Spot> rejected = new HashSet<>();
        int repeatFills = 0;
        long repeatNanos = 0;
        int repeatChanged = 0;
        // Where the fill time goes.
        long testNanos = 0;
        long atFirstNanos = 0;
        Map<String, Integer> fullBy = new TreeMap<>();
        for (BlockPos offset : BlockPos.spiralAround(BlockPos.ZERO, radius / 8, Direction.EAST, Direction.SOUTH)) {
            if (System.nanoTime() - begin >= WALK_CAP_NANOS) {
                end = "work cap";
                break;
            }
            columns++;
            int x = origin.getX() + offset.getX() * 8;
            int z = origin.getZ() + offset.getZ() * 8;
            for (int y : heights) {
                Holder<Biome> holder = source.getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(y),
                    QuartPos.fromBlock(z), sampler);
                if (!targets.contains(holder)) {
                    continue;
                }
                // The first matching height decides the column, as in vanilla.
                matching++;
                BlockPos column = new BlockPos(x, y, z);
                Fill patch = fill(level, holder, column, memory);
                fillNanos += patch.totalNanos();
                samples += patch.samples();
                tests += patch.chunks();
                testNanos += patch.testNanos();
                patch.fullBy().forEach((where, count) -> fullBy.merge(where, count, Integer::sum));
                if (patch.totalNanos() > longestNanos) {
                    longestNanos = patch.totalNanos();
                    longestAt = column;
                }
                // A memory of rejected (chunk, height) pairs would have skipped this fill.
                Spot spot = new Spot(new ChunkPos(column), QuartPos.fromBlock(y));
                if (rejected.contains(spot)) {
                    repeatFills++;
                    repeatNanos += patch.totalNanos();
                    if (patch.firstFull() == null) {
                        repeatChanged++;
                    }
                } else if (patch.firstFull() != null) {
                    rejected.add(spot);
                }
                if (patch.firstFull() == null) {
                    found = column;
                    foundPatch = patch;
                } else if (patch.firstIndex() == 1) {
                    atFirst++;
                    atFirstNanos += patch.totalNanos();
                } else {
                    deeper++;
                    MNapBase.LOGGER.info("biome walk: rejected {} at #{} {} (distance {}), {} samples, {} us",
                        column.toShortString(), patch.firstIndex(), patch.firstFull(),
                        patch.firstFull().getChessboardDistance(new ChunkPos(column)), patch.samples(),
                        patch.totalNanos() / 1_000);
                }
                break;
            }
            if (found != null) {
                break;
            }
        }
        String result = found != null
            ? "NEW at " + found.toShortString() + " (" + foundPatch.chunks() + " chunks, "
                + foundPatch.totalNanos() / 1_000 + " us)"
            : "no NEW column (" + end + ")";
        String summary = "biomenew from " + origin.toShortString() + ", radius " + radius + ": " + result
            + " | " + columns + " columns, " + matching + " matching, rejected " + atFirst + " at #1 and " + deeper
            + " deeper | fills " + fillNanos / 1_000_000 + " ms, " + samples + " samples, " + tests
            + " chunk tests, longest " + longestNanos / 1_000 + " us"
            + (longestAt == null ? "" : " at " + longestAt.toShortString())
            + " | chunk tests " + testNanos / 1_000_000 + " ms, #1 rejections " + atFirstNanos / 1_000_000
            + " ms, full by source " + fullBy
            + " | rejection memory: " + repeatFills + " repeat fills, " + repeatNanos / 1_000_000 + " ms"
            + (repeatChanged > 0 ? ", " + repeatChanged + " CHANGED" : "")
            + " | chunk memory: " + memory.knownSamples + " known samples (" + memory.knownChunks + " chunks, "
            + memory.knownSampleNanos / 1_000_000 + " ms), " + memory.knownFull + " known full + "
            + memory.knownNotFull + " known not-full tests (" + memory.knownTestNanos / 1_000_000 + " ms)"
            + (memory.changed > 0 ? ", " + memory.changed + " CHANGED" : "")
            + " | total " + (System.nanoTime() - begin) / 1_000_000 + " ms";
        MNapBase.LOGGER.info("biome walk: {}", summary);
        return new Walk(found, summary);
    }

    // Flood-fills the patch around a result: the chunks, reached through their four neighbours out to RADIUS,
    // with at least one quart cell of the result's biome at the result's height.  Each patch chunk is tested for
    // 'full' in fill order, stopping at the first full one, as BiomePatchCheck does.  memory only counts what it
    // would have known.  Server thread only.
    private static Fill fill(ServerLevel level, Holder<Biome> biome, BlockPos result, Memory memory) {
        long begin = System.nanoTime();
        BiomeSource source = level.getChunkSource().getGenerator().getBiomeSource();
        Climate.Sampler sampler = level.getChunkSource().randomState().sampler();
        int quartY = QuartPos.fromBlock(result.getY());
        ChunkPos start = new ChunkPos(result);

        Set<ChunkPos> seen = new HashSet<>();
        ArrayDeque<ChunkPos> queue = new ArrayDeque<>();
        seen.add(start);
        queue.add(start);
        int patch = 0;
        int samples = 0;
        Map<String, Integer> fullBy = new TreeMap<>();
        long testNanos = 0;
        ChunkPos firstFull = null;
        int firstIndex = 0;
        while (!queue.isEmpty()) {
            ChunkPos chunk = queue.poll();
            // The result's own chunk is in the patch without a sample: the matching column is in it.
            if (!chunk.equals(start)) {
                long sampleBegin = System.nanoTime();
                int samplesBefore = samples;
                int baseX = QuartPos.fromSection(chunk.x);
                int baseZ = QuartPos.fromSection(chunk.z);
                boolean match = false;
                sampling:
                for (int qx : CELLS) {
                    for (int qz : CELLS) {
                        samples++;
                        if (source.getNoiseBiome(baseX + qx, quartY, baseZ + qz, sampler).equals(biome)) {
                            match = true;
                            break sampling;
                        }
                    }
                }
                // A memory would already know this chunk's answer at this height.
                if (!memory.sampled.add(new Spot(chunk, quartY))) {
                    memory.knownChunks++;
                    memory.knownSamples += samples - samplesBefore;
                    memory.knownSampleNanos += System.nanoTime() - sampleBegin;
                }
                if (!match) {
                    continue;
                }
            }
            patch++;
            long testBegin = System.nanoTime();
            String full = FootprintCheck.fullIn(level, chunk);
            long testTime = System.nanoTime() - testBegin;
            testNanos += testTime;
            // A memory would already know whether this chunk is full.
            boolean isFull = full != null;
            Boolean before = memory.tested.put(chunk, isFull);
            if (before != null) {
                boolean wasFull = before;
                if (wasFull) {
                    memory.knownFull++;
                } else {
                    memory.knownNotFull++;
                }
                memory.knownTestNanos += testTime;
                if (wasFull != isFull) {
                    memory.changed++;
                }
            }
            if (isFull) {
                fullBy.merge(full, 1, Integer::sum);
                firstFull = chunk;
                firstIndex = patch;
                break;
            }
            for (int i = 0; i < 4; i++) {
                ChunkPos next = new ChunkPos(chunk.x + STEP_X[i], chunk.z + STEP_Z[i]);
                if (next.getChessboardDistance(start) <= RADIUS && seen.add(next)) {
                    queue.add(next);
                }
            }
        }
        return new Fill(patch, samples, System.nanoTime() - begin, testNanos, fullBy, firstFull, firstIndex);
    }
}
