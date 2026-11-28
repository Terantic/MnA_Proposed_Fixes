package com.terantic.mnapfixes.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;

// The two private parts of ChunkMap that FootprintCheck (and FootprintProbe) need to see
// if a chunk has ever been generated: holders at any ticket level, and holders queued to
// unload but not yet saved.
@Mixin(ChunkMap.class)
public interface ChunkMapAccessor {
    // A chunk's holder at any ticket level, so also the full chunks getChunkNow no longer shows.
    // Null if not in memory.
    @Invoker("getVisibleChunkIfPresent")
    ChunkHolder mnapfixes$getVisibleChunkIfPresent(long chunkPos);

    // Holders taken out of the visible map whose save hasn't run yet.  Server thread only; read it--NEVER change it.
    @Accessor("pendingUnloads")
    Long2ObjectLinkedOpenHashMap<ChunkHolder> mnapfixes$getPendingUnloads();
}
