package com.terantic.mnapfixes.search;

import java.util.concurrent.CompletableFuture;

import com.mna.rituals.effects.WorldUtils;
import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.config.MnapConfig;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;

// Biome compasses in "New Generation Only", a mode MnA doesn't have for biomes.  MnA starts and ends such a search
// like its own: one per player, its messages, and its write to the compass.  Only the looking happens here, a little
// each tick, because only the server thread may ask whether a chunk has been generated.
public final class CompassSearches {

    // Starts a search with MnA's own values and returns the future MnA waits for.  Null when the engine can't search
    // this level; MnA's own search should run then.
    public static CompletableFuture<BlockPos> startBiome(ServerLevel level, BlockPos origin, ResourceLocation key) {
        String refusal = BiomeSearchJob.refusal(level);
        if (refusal != null) {
            MNapBase.LOGGER.info("biome search: left to MnA ({}), {}", refusal, key);
            return null;
        }
        ResourceKey<Biome> biome = ResourceKey.create(Registries.BIOME, key);
        BiomeSearchJob job = new BiomeSearchJob(level, holder -> holder.is(biome), origin,
            WorldUtils.BIOME_SEARCH_RADIUS, WorldUtils.BIOME_HORIZONTAL_STEP, WorldUtils.BIOME_VERTICAL_STEP, true);
        MNapBase.LOGGER.info("biome search: {} from {}, new generation only", key, origin.toShortString());

        CompletableFuture<BlockPos> search = new CompletableFuture<>();
        MnaSearches.track(search);
        int startTick = level.getServer().getTickCount();
        SearchScheduler.start(job, MnapConfig::tickBudgetNanos, done -> {
            MNapBase.LOGGER.info("biome search: {} {} after {} ticks, {} steps, {} ms of work, {} columns, longest step {} ms, result={}, {}",
                key, done.status(), level.getServer().getTickCount() - startTick, done.steps(),
                done.workNanos() / 1_000_000, done.columns(), done.longestStepNanos() / 1_000_000,
                done.result(), done.checkSummary());
            search.complete(done.result());
        });
        // MnaSearches ends the search early when the player leaves or the server stops.  Stop looking then.
        search.whenComplete((pos, error) -> SearchScheduler.cancel(job));
        return search;
    }

    private CompassSearches() {}
}
