package com.terantic.mnapfixes.search;

import java.util.NoSuchElementException;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;

public class RingIterator {

    public record Candidate(ChunkPos chunk, int ring, int indexInRing) {}

    private final RandomSpreadStructurePlacement placement;
    private final long seed;
    private final int originChunkX;
    private final int originChunkZ;
    private final int maxRing;

    private int ring = 0;
    private int dx = 0;
    private int dz = 0;
    private int indexInRing = 0;
    private boolean done = false;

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

    private boolean onOutline() {
        return dx == -ring || dx == ring || dz == -ring || dz == ring;
    }
    
}
