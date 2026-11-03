package com.terantic.mnapfixes.search;

import java.util.HashMap;
import java.util.Map;

import com.terantic.mnapfixes.MNapBase;

import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

// Per-level facts a search needs that can't change during a server session, built on first use.
@Mod.EventBusSubscriber(modid = MNapBase.MODID)
public class LevelCache {

    private record Entry(RegionSnapshot snapshot, String climateProblem) {}

    // Keyed by the ServerLevel object itself, *not* its dimention name.  In single player, opening another world
    // int he same JVM creates new ServerLevel objects, so a stale entry can *never* be picked up by accident.
    // Server thread only, like the SearchScheduler.
    private static final Map<ServerLevel, Entry> entries = new HashMap<>();

    public static RegionSnapshot snapshot(ServerLevel level) {
        return entries.computeIfAbsent(level, LevelCache::build).snapshot();
    }

    // Null when the climate spot check passed, otherwise holds why it failed.
    public static String climateProblem(ServerLevel level) {
        return entries.computeIfAbsent(level, LevelCache::build).climateProblem();
    }

    private static Entry build(ServerLevel level) {
        long start = System.nanoTime();
        RegionSnapshot snapshot = new RegionSnapshot(level);
        String climateProblem = BiomePrecheck.checkClimateShape(level);
        MNapBase.LOGGER.info("LevelCache: {} built in {} ms: {} regions with data, climate {}",
                level.dimension().location(), (System.nanoTime() - start) / 1_000_000, snapshot.size(),
                climateProblem == null ? "ok" : climateProblem);
        return new Entry(snapshot, climateProblem);
    }

    @SubscribeEvent 
    public static void onServerStopping(ServerStoppingEvent event) {
        if (!entries.isEmpty()) {
            MNapBase.LOGGER.info("LevelCache: cleared {} level(s)", entries.size());
            entries.clear();
        }
    }
    
}
