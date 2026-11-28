package com.terantic.mnapfixes.search;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;

// Biome "New Generation Only": a matching column is new while no full chunk of its patch lies within
// radius chunks (the server config's biomeNewMode.radiusChunks, fixed for the search).  One object per
// search; it remembers only what can't change during the search.  The patch is the connected run of chunks (by
// their four neighbours) that hold a target biome at the matched height.  "Full" is FootprintCheck's test.
final class BiomePatchCheck {

    // How far the fill reaches from the column's chunk, in chunks (16, the default and maximum: a 33 x 33 box).
    private final int radius;

    // The four neighbours of a chunk: east, west, south, north.
    private static final int[] STEP_X = { 1, -1, 0, 0 };
    private static final int[] STEP_Z = { 0, 0, 1, -1 };

    // Every quart cell of a chunk, per axis, the middle one (block 8) first.
    private static final int[] CELLS = { 2, 0, 1, 3 };

    // A chunk at one quart height.
    private record Spot(ChunkPos chunk, int quartY) {}

    private final ServerLevel level;
    private final BiomeSource source;
    private final Climate.Sampler sampler;
    private final Set<Holder<Biome>> targets;

    // Columns' (chunk, height) found not new.  Permanent: a rejection rests on a full chunk.
    private final Set<Spot> rejected = new HashSet<>();
    // Each chunk's patch membership at a height, once sampled.  Permanent: the biome noise doesn't change.
    private final Map<Spot, Boolean> inPatch = new HashMap<>();
    // Chunks seen full.  Permanent: a full chunk never goes back.  "Not full" is never kept.
    private final Set<ChunkPos> full = new HashSet<>();

    // For summary(): columns checked, columns found not new, how many of those came from memory, and the time.
    private int checks;
    private int rejections;
    private int remembered;
    private long nanos;

    // The search's own level, biome source, sampler and target set, so the patch is made of the biomes it matches.
    BiomePatchCheck(ServerLevel level, BiomeSource source, Climate.Sampler sampler, Set<Holder<Biome>> targets,
            int radius) {
        this.level = level;
        this.source = source;
        this.sampler = sampler;
        this.targets = targets;
        this.radius = radius;
    }

    // Is the column at this matched position new?
    boolean isNew(BlockPos column) {
        long begin = System.nanoTime();
        checks++;
        Spot spot = new Spot(new ChunkPos(column), QuartPos.fromBlock(column.getY()));
        boolean isNew;
        if (rejected.contains(spot)) {
            remembered++;
            isNew = false;
        } else {
            isNew = fill(spot.chunk(), spot.quartY());
            if (!isNew) {
                rejected.add(spot);
            }
        }
        if (!isNew) {
            rejections++;
        }
        nanos += System.nanoTime() - begin;
        return isNew;
    }

    // The patch from start, nearest first; false at the first full patch chunk.
    private boolean fill(ChunkPos start, int quartY) {
        Set<ChunkPos> seen = new HashSet<>();
        ArrayDeque<ChunkPos> queue = new ArrayDeque<>();
        seen.add(start);
        queue.add(start);
        while (!queue.isEmpty()) {
            ChunkPos chunk = queue.poll();
            // The column's own chunk is in the patch without a sample: the matching column is in it.
            if (!chunk.equals(start) && !inPatch(chunk, quartY)) {
                continue;
            }
            if (isFull(chunk)) {
                return false;
            }
            for (int i = 0; i < 4; i++) {
                ChunkPos next = new ChunkPos(chunk.x + STEP_X[i], chunk.z + STEP_Z[i]);
                if (next.getChessboardDistance(start) <= radius && seen.add(next)) {
                    queue.add(next);
                }
            }
        }
        return true;
    }

    // Does any cell of the chunk at this height hold a target biome?  Remembered.
    private boolean inPatch(ChunkPos chunk, int quartY) {
        return inPatch.computeIfAbsent(new Spot(chunk, quartY), spot -> sample(spot.chunk(), spot.quartY()));
    }

    // Samples the chunk's 16 quart cells at this height, middle first, until one holds a target biome.
    private boolean sample(ChunkPos chunk, int quartY) {
        int baseX = QuartPos.fromSection(chunk.x);
        int baseZ = QuartPos.fromSection(chunk.z);
        for (int qx : CELLS) {
            for (int qz : CELLS) {
                if (targets.contains(source.getNoiseBiome(baseX + qx, quartY, baseZ + qz, sampler))) {
                    return true;
                }
            }
        }
        return false;
    }

    // Full in any source (FootprintCheck.fullIn).  A full chunk is remembered; a failed scan counts as full this
    // time only.
    private boolean isFull(ChunkPos chunk) {
        if (full.contains(chunk)) {
            return true;
        }
        String where = FootprintCheck.fullIn(level, chunk);
        if (where == null) {
            return false;
        }
        if (!FootprintCheck.SCAN_FAILED.equals(where)) {
            full.add(chunk);
        }
        return true;
    }

    // For the logs.
    String summary() {
        return "radius " + radius + ", " + checks + " checks, " + rejections + " not new (" + remembered
            + " remembered), " + nanos / 1_000 + " us; remembers " + rejected.size() + " rejections, "
            + inPatch.size() + " chunk samples, " + full.size() + " full chunks";
    }
}
