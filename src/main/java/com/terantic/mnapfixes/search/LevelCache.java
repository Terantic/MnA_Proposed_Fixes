package com.terantic.mnapfixes.search;

import java.util.HashMap;
import java.util.Map;

import com.terantic.mnapfixes.MNapBase;

import net.minecraft.server.level.ServerLevel;

import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

// Per-level facts a search needs, worked out once per server session on first use: the region snapshot
// (deliberately never refreshed, see snapshot()) and the climate spot check.
@Mod.EventBusSubscriber(modid = MNapBase.MODID)
public class LevelCache {

    // One level's facts: its region snapshot, and the climate spot check's result (null when it passed).
    private record Entry(RegionSnapshot snapshot, String climateProblem) {}

    // Keyed by the ServerLevel object itself, *not* its dimension name.  In single player, opening another world
    // in the same JVM creates new ServerLevel objects, so a stale entry can *never* be picked up by accident.
    // Server thread only, like the SearchScheduler.
    private static final Map<ServerLevel, Entry> entries = new HashMap<>();

    // The regions that held saved chunks the first time this level was searched this session.  It's never
    // refreshed: a region saved later holds only chunks this session made, with today's worldgen, which the
    // shortcuts describe exactly.
    public static RegionSnapshot snapshot(ServerLevel level) {
        return entries.computeIfAbsent(level, LevelCache::build).snapshot();
    }

    // Null when the climate spot check passed, otherwise holds why it failed.
    public static String climateProblem(ServerLevel level) {
        return entries.computeIfAbsent(level, LevelCache::build).climateProblem();
    }

    // Lists the regions and runs the climate spot check, once per level per session.
    private static Entry build(ServerLevel level) {
        long start = System.nanoTime();
        RegionSnapshot snapshot = new RegionSnapshot(level);
        String climateProblem = BiomePrecheck.checkClimateShape(level);
        MNapBase.LOGGER.info("LevelCache: {} built in {} ms: {} regions with data, climate {}",
            level.dimension().location(), (System.nanoTime() - start) / 1_000_000, snapshot.size(),
            climateProblem == null ? "ok" : climateProblem);
        return new Entry(snapshot, climateProblem);
    }

    // A world's levels end with its server; empty the map so the next world builds its own.
    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        if (!entries.isEmpty()) {
            MNapBase.LOGGER.info("LevelCache: cleared {} level(s)", entries.size());
            entries.clear();
        }
    }
}
