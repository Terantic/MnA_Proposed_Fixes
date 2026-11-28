package com.terantic.mnapfixes.search;

import java.util.NoSuchElementException;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;

// The candidate chunks of a random-spread placement, in the order vanilla's locate visits them
// (ChunkGenerator.getNearestGeneratedStructure).  The world is cut into square cells, spacing chunks on a side,
// and each cell holds one potential start chunk.  Ring 0 is the origin's own cell; ring r is the outline of the
// square of cells r away, walked as vanilla's two loops walk it: dx from -r to r, and for each, dz from -r to r.
// Unlike vanilla's loops it can stop between any two candidates and carry on later, so a search can run in steps.
public class RingIterator {

    // One candidate chunk, its ring, and its place in that ring (from 1; the bench checks the order with it).
    public record Candidate(ChunkPos chunk, int ring, int indexInRing) {}

    // The walk: the placement (its grid and salt), the level seed, the origin's chunk, and the last ring
    // (inclusive).
    private final RandomSpreadStructurePlacement placement;
    private final long seed;
    private final int originChunkX;
    private final int originChunkZ;
    private final int maxRing;

    // Where the walk stands: the next cell's ring and its offset in cells from the origin's cell, and how many
    // candidates of the current ring have been handed out.
    private int ring = 0;
    private int dx = 0;
    private int dz = 0;
    private int indexInRing = 0;
    private boolean done = false;

    // origin is a block position; the walk is centered on its chunk.
    public RingIterator(RandomSpreadStructurePlacement placement, long seed, BlockPos origin, int maxRing) {
        this.placement = placement;
        this.seed = seed;
        this.originChunkX = SectionPos.blockToSectionCoord(origin.getX());
        this.originChunkZ = SectionPos.blockToSectionCoord(origin.getZ());
        this.maxRing = maxRing;
    }

    public boolean hasNext() {
        return !done;
    }

    // Hands out the current cell's candidate, then moves to the next cell.
    public Candidate next() {
        if (done) {
            throw new NoSuchElementException();
        }
        int spacing = placement.spacing();
        ChunkPos chunk = placement.getPotentialStructureChunk(
            seed, originChunkX + spacing * dx, originChunkZ + spacing * dz);
        indexInRing++;
        Candidate candidate = new Candidate(chunk, ring, indexInRing);
        advance();
        return candidate;
    }

    // To the next cell on the current ring's outline, or out to the next ring.  Past maxRing, the walk is done.
    private void advance() {
        do {
            dz++;
            if (dz > ring) {
                dz = -ring;
                dx++;
                if (dx > ring) {
                    ring++;
                    if (ring > maxRing) {
                        done = true;
                        return;
                    }
                    dx = -ring;
                    dz = -ring;
                    indexInRing = 0;
                }
            }
        } while (!onOutline());
    }

    // Cells inside the square belong to earlier rings; vanilla skips them, and so does this.
    private boolean onOutline() {
        return dx == -ring || dx == ring || dz == -ring || dz == ring;
    }
}
