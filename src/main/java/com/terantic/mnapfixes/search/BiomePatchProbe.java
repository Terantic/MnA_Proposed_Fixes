package com.terantic.mnapfixes.search;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.HashMap;

import com.terantic.mnapfixes.MNapBase;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;

// Dev tool, log only: the biome patch around a compass result.
public final class BiomePatchProbe {

    // How far the fill reaches from the result's chunk, in chunks (a 33 x 33 box).
    static final int RADIUS = 16;

    // The four neighbours of a chunk: east, west, south, north.
    private static final int[] STEP_X = { 1, -1, 0, 0 };
    private static final int[] STEP_Z = { 0, 0, 1, -1 };

    // The quart cells of a chunk to sample, per axis (a chunk is 4 x 4 cells of 4 blocks): all 16,
    // starting with cell 2, which holds the chunk's middle column.
    private static final int[] EVERY = { 2, 0, 1, 3 };

    // The walk's work cap: a dev walk still going after this long stops and says so.
    private static final long WALK_CAP_NANOS = 60_000_000_000L;

    // One fill's numbers.  firstFull is null when no patch chunk is full: the verdict is NEW.
    private record Fill(int chunks, int samples, boolean atEdge, long totalNanos, long testNanos,
            Map<String, Integer> fullBy, ChunkPos firstFull, int firstIndex, long firstNanos, int nearest) {}

    // A chunk at one quart height: the key for what a walk already knows there.
    private record Spot(ChunkPos chunk, int quartY) {}

    // Count only: what a memory kept for one walk would already know.  Every fill still does
    // all of its work, so no answer changes; 'changed' counts repeated chunk tests whose answer differed.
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

    // The whole patch and its verdict, logged.  Server thread only.
    public static void probe(ServerLevel level, Holder<Biome> biome, BlockPos result) {
        ChunkPos start = new ChunkPos(result);
        Fill patch = fill(level, biome, result, false, new Memory());
        MNapBase.LOGGER.info("biome patch: result {} in chunk {}, {} chunks in the patch within {}{}, {} samples, {} us ({} us of chunk tests)",
            result.toShortString(), start, patch.chunks(), RADIUS, patch.atEdge() ? " (reaches the edge)" : "",
            patch.samples(), patch.totalNanos() / 1_000, patch.testNanos() / 1_000);
        if (patch.firstFull() == null) {
            MNapBase.LOGGER.info("biome verdict: NEW, none of {} patch chunks full", patch.chunks());
        } else {
            MNapBase.LOGGER.info("biome verdict: NOT NEW at #{} of {} {} (distance {}), early stop after {} us; full by source {}, nearest at distance {}",
                patch.firstIndex(), patch.chunks(), patch.firstFull(), patch.firstFull().getChessboardDistance(start),
                patch.firstNanos() / 1_000, patch.fullBy(), patch.nearest());
        }
    }

    // MnA's biome spiral (columns 8 blocks apart, heights 64 apart outward from the origin's Y), with the
    // early-stopping patch test at each column's first matching height.  NOT NEW goes on to the next column; the
    // walk ends at the first NEW column, the radius, or the work cap.  Unpaced: dev single-player only.  Logs
    // each rejection past #1 and returns the summary.  Server thread only.
    public static Walk walk(ServerLevel level, Predicate<Holder<Biome>> biome, BlockPos origin, int radius) {
        long begin = System.nanoTime();
        BiomeSource source = level.getChunkSource().getGenerator().getBiomeSource();
        Climate.Sampler sampler = level.getChunkSource().randomState().sampler();
        // BiomeSearchJob's setup, with MnA's values (WorldUtils.locateBiome: 8 across, 64 up).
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
                Fill patch = fill(level, holder, column, true, memory);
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
            + " | (m1) " + repeatFills + " repeat fills, " + repeatNanos / 1_000_000 + " ms"
            + (repeatChanged > 0 ? ", " + repeatChanged + " CHANGED" : "")
            + " | (m2) " + memory.knownSamples + " known samples (" + memory.knownChunks + " chunks, "
            + memory.knownSampleNanos / 1_000_000 + " ms), " + memory.knownFull + " known full + "
            + memory.knownNotFull + " known not-full tests (" + memory.knownTestNanos / 1_000_000 + " ms)"
            + (memory.changed > 0 ? ", " + memory.changed + " CHANGED" : "")
            + " | total " + (System.nanoTime() - begin) / 1_000_000 + " ms";
        MNapBase.LOGGER.info("biome walk: {}", summary);
        return new Walk(found, summary);
    }

    // The patch around result: every quart cell at the result's height, four neighbours, out to RADIUS; each
    // patch chunk tested for 'full' in fill order.  With stopAtFull it ends at the first full chunk, as the
    // real test will.  memory only counts what it would have known.  Server thread only.
    private static Fill fill(ServerLevel level, Holder<Biome> biome, BlockPos result, boolean stopAtFull,
            Memory memory) {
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
        boolean atEdge = false;
        Map<String, Integer> fullBy = new TreeMap<>();
        long testNanos = 0;
        ChunkPos firstFull = null;
        int firstIndex = 0;
        long firstNanos = 0;
        int nearest = Integer.MAX_VALUE;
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
                for (int qx : EVERY) {
                    for (int qz : EVERY) {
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
            if (chunk.getChessboardDistance(start) == RADIUS) {
                atEdge = true;
            }
            long testBegin = System.nanoTime();
            String full = FootprintCheck.fullIn(level, chunk);
            long testTime = System.nanoTime() - testBegin;
            testNanos += testTime;
            // (m2) A memory would already know whether this chunk is full.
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
                nearest = Math.min(nearest, chunk.getChessboardDistance(start));
                if (firstFull == null) {
                    firstFull = chunk;
                    firstIndex = patch;
                    firstNanos = System.nanoTime() - begin;
                    if (stopAtFull) {
                        break;
                    }
                }
            }
            for (int i = 0; i < 4; i++) {
                ChunkPos next = new ChunkPos(chunk.x + STEP_X[i], chunk.z + STEP_Z[i]);
                if (next.getChessboardDistance(start) <= RADIUS && seen.add(next)) {
                    queue.add(next);
                }
            }
        }
        return new Fill(patch, samples, atEdge, System.nanoTime() - begin, testNanos, fullBy,
            firstFull, firstIndex, firstNanos, nearest);
    }
}