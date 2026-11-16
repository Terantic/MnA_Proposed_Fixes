package com.terantic.mnapfixes.search;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.structure.Structure;

// One-entry slot that carries finished ritual to MnA's locate, which then runs in
// the same ritual call.  Server thread only (ritual ticks and MnA's locate both run there),
// so no locking.

public final class LocateHandoff {

    private static SearchJob pending;

    public static void offer(SearchJob job) {
        pending = job;
    }

    public static void clear() {
        pending = null;
    }

    // One shot: Empties the slot, returns only for what was this search, else null
    public static SearchJob take(ServerLevel level, BlockPos origin, HolderSet<Structure> structures) {
        SearchJob job = pending;
        pending = null;
        if (job != null && job.level() == level && job.origin().equals(origin)
                && structures.size() == 1 && structures.get(0) == job.structure()) {
            return job;
        }
        return null;
    }
    
}
