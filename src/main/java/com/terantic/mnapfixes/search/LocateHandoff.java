package com.terantic.mnapfixes.search;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.structure.Structure;

// One-entry slot that carries a finished ritual search to MnA's locate, which then runs in
// the same ritual call.  Server thread only (ritual ticks and MnA's locate both run there),
// so no locking.  The ritual's own MnA code asks WorldUtils for the locate as usual, and
// WorldUtilsMixin answers from this slot instead of searching a second time.
public final class LocateHandoff {

    // The finished search, and for a biome search the biome's ID.
    private static PacedSearch pending;
    private static ResourceLocation pendingBiome;

    // Called by the ritual just before it lets MnA's ritual code run.
    public static void offer(SearchJob job) {
        pending = job;
        pendingBiome = null;
    }

    // A biome job holds MnA's test, not the biome's ID, so the ID travels with it.
    public static void offerBiome(BiomeSearchJob job, ResourceLocation biome) {
        pending = job;
        pendingBiome = biome;
    }

    // Empties the slot; the ritual calls it once MnA's code has run, whether or not the locate took the answer.
    public static void clear() {
        pending = null;
        pendingBiome = null;
    }

    // One shot: empties the slot, and returns the search only if it's the one asked for (same level, origin
    // and structure); else null.
    public static SearchJob take(ServerLevel level, BlockPos origin, HolderSet<Structure> structures) {
        PacedSearch job = pending;
        clear();
        if (job instanceof SearchJob structureJob && structureJob.level() == level
                && structureJob.origin().equals(origin)
                && structures.size() == 1 && structures.get(0) == structureJob.structure()) {
            return structureJob;
        }
        return null;
    }

    // The same for a biome search: same level, same origin, same biome ID.
    public static BiomeSearchJob takeBiome(ServerLevel level, BlockPos origin, ResourceLocation biome) {
        PacedSearch job = pending;
        ResourceLocation offered = pendingBiome;
        clear();
        if (job instanceof BiomeSearchJob biomeJob && biomeJob.level() == level
                && biomeJob.origin().equals(origin) && biome.equals(offered)) {
            return biomeJob;
        }
        return null;
    }
}
