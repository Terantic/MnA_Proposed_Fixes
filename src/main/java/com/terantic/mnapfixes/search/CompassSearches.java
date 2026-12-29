package com.terantic.mnapfixes.search;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import com.mna.items.artifice.ThaumaturgicCompass;
import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.api.CompassTarget;
import com.terantic.mnapfixes.api.CompassTargetDeliveredEvent;
import com.terantic.mnapfixes.config.MnapConfig;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.structure.Structure;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

// Rituals got the metered treatment.  Now the compasses do too!
// MnA's Thaumaturgic Compass searches inside the click, which can freeze the server.  Here the click starts a
// search that SearchScheduler steps a little each tick (one search per player), and the result is written to the
// compass when it ends, if that compass still wants it.  Searches the engine can't take stay with MnA.
@Mod.EventBusSubscriber(modid = MNapBase.MODID)
public final class CompassSearches {

    // NBT key on the compass: the ID of the search it waits for, so delivery can find that stack again.
    private static final String JOB_TAG = "mnapfixes_job";

    // What one player's running search is for.
    private record Running(PacedSearch job, UUID jobId, ResourceLocation key,
            ThaumaturgicCompass.TrackType type, boolean newOnly) {}

    // One running search per player!  Server thread only, like the scheduler's list.
    private static final Map<UUID, Running> running = new HashMap<>();

    // What the engine is looking for--or null if MnA is handling it.
    public static Holder<Structure> route(ServerLevel level, ResourceLocation key) {
        if (key == null) {
            MNapBase.LOGGER.info("compass route: MnA (compass has no key)");
            return null;
        }
        Holder<Structure> structure = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
            .getHolder(ResourceKey.create(Registries.STRUCTURE, key)).orElse(null);
        if (structure == null) {
            MNapBase.LOGGER.info("compass route: MnA ({} is not a structure)", key);
            return null;
        }
        String refusal = SearchJob.refusal(level, HolderSet.direct(structure));
        if (refusal != null) {
            MNapBase.LOGGER.info("compass route: MnA ({}), {}", refusal, key);
            return null;
        }
        MNapBase.LOGGER.info("compass route: engine, {}", key);
        return structure;
    }

    // The biome the engine should look for, or null if MnA is handling it.  The key is looked up the way MnA's
    // own WorldUtils.locateBiome does.
    public static Biome routeBiome(ServerLevel level, ResourceLocation key) {
        if (key == null) {
            MNapBase.LOGGER.info("compass route: MnA (compass has no key)");
            return null;
        }
        Biome biome = level.registryAccess().registryOrThrow(Registries.BIOME).get(key);
        if (biome == null) {
            MNapBase.LOGGER.info("compass route: MnA ({} is not a biome)", key);
            return null;
        }
        String refusal = BiomeSearchJob.refusal(level);
        if (refusal != null) {
            MNapBase.LOGGER.info("compass route: MnA ({}), {}", refusal, key);
            return null;
        }
        MNapBase.LOGGER.info("compass route: engine, biome {}", key);
        return biome;
    }

    // Start a paced search for this compass.  Returns false when MnA owns the search.
    public static boolean start(ServerPlayer player, ItemStack stack, boolean newOnly) {
        ResourceLocation key = ThaumaturgicCompass.getTrackedID(stack);
        ServerLevel level = player.serverLevel();
        Holder<Structure> structure = route(level, key);
        if (structure == null) {
            return false;
        }
        if (isRepeat(player, stack, key, ThaumaturgicCompass.TrackType.Structure, newOnly)) {
            return true;
        }
        // MnA's "New Generation Only" (skipGeneratedChunks) gets the real test: no full chunk under the structure
        // (FootprintCheck), and nothing claimed.  100 rings, MnA's own radius.
        SearchJob job = new SearchJob(level, structure, SearchJob.soleRandomSpread(level, structure),
            BlockPos.containing(player.position()), 100,
            newOnly ? SearchJob.Mode.NEW_ONLY : SearchJob.Mode.NORMAL);
        UUID playerId = player.getUUID();
        UUID jobId = track(player, stack, job, key, ThaumaturgicCompass.TrackType.Structure, newOnly);
        int startTick = level.getServer().getTickCount();
        SearchScheduler.start(job, MnapConfig::tickBudgetNanos, MnapConfig.structureGiveUpSteps(),
            done -> deliver(done, playerId, jobId, key, startTick));
        return true;
    }

    // Start a paced biome search for this compass, with MnA's own test and values (WorldUtils.locateBiome).
    // Returns false when MnA owns the search.
    public static boolean startBiome(ServerPlayer player, ItemStack stack) {
        ResourceLocation key = ThaumaturgicCompass.getTrackedID(stack);
        ServerLevel level = player.serverLevel();
        Biome biome = routeBiome(level, key);
        if (biome == null) {
            return false;
        }
        // Biome "New Generation Only": the compass's own mode, while the feature is on.
        boolean newOnly = isNewOnly(stack, ThaumaturgicCompass.TrackType.Biome);
        if (isRepeat(player, stack, key, ThaumaturgicCompass.TrackType.Biome, newOnly)) {
            return true;
        }
        BiomeSearchJob job = new BiomeSearchJob(level, holder -> holder.isBound() && holder.get().equals(biome),
            player.blockPosition(), 6400, 8, 64, newOnly);
        UUID playerId = player.getUUID();
        UUID jobId = track(player, stack, job, key, ThaumaturgicCompass.TrackType.Biome, newOnly);
        int startTick = level.getServer().getTickCount();
        // No step limit, in either mode: MnA's own radius (6400 blocks) ends the spiral.
        SearchScheduler.start(job, MnapConfig::tickBudgetNanos,
            done -> deliverBiome(done, playerId, jobId, key, startTick));
        return true;
    }

    // The mode a search for this compass runs in: its "New Generation Only" flag, for a Biome compass only
    // while the feature is on.
    private static boolean isNewOnly(ItemStack stack, ThaumaturgicCompass.TrackType type) {
        return ThaumaturgicCompass.getTrackMode(stack)
            && (type != ThaumaturgicCompass.TrackType.Biome || MnapConfig.biomeNewModeEnabled());
    }

    // The same compass asking for the same search again is ignored, with MnA's "Re-searching...".
    private static boolean isRepeat(ServerPlayer player, ItemStack stack, ResourceLocation key,
            ThaumaturgicCompass.TrackType type, boolean newOnly) {
        Running previous = running.get(player.getUUID());
        if (previous != null && hasJob(stack, previous.jobId()) && previous.key().equals(key)
                && previous.type() == type && previous.newOnly() == newOnly) {
            MNapBase.LOGGER.info("compass search: same search already running ({} steps so far), click ignored",
                previous.job().steps());
            player.sendSystemMessage(Component.translatable("item.mna.thaumaturgic_compass.searching"));
            return true;
        }
        return false;
    }

    // A new search replaces the player's running one, whatever it looks for.  Tags the compass, remembers the
    // search, and tells the player; returns the new job ID.
    private static UUID track(ServerPlayer player, ItemStack stack, PacedSearch job, ResourceLocation key,
            ThaumaturgicCompass.TrackType type, boolean newOnly) {
        Running previous = running.get(player.getUUID());
        if (previous != null) {
            cancel(player, previous);
        }
        UUID jobId = UUID.randomUUID();
        stack.getOrCreateTag().putUUID(JOB_TAG, jobId);
        running.put(player.getUUID(), new Running(job, jobId, key, type, newOnly));
        player.sendSystemMessage(Component.translatable("item.mna.thaumaturgic_compass.searching"));
        return jobId;
    }

    // Runs once, on the server thread, when the scheduler finishes the job.
    private static void deliver(SearchJob job, UUID playerId, UUID jobId, ResourceLocation key, int startTick) {
        CompassTarget target = job.status() == SearchJob.Status.FOUND
            ? StructureTargets.probe(job.level(), job.structure(), job.resultChunk())
            : null;

        MNapBase.LOGGER.info("compass result: {} after {} steps over {} ticks, {} ms of work, {} candidates, {} confirmations ({} ms), longest step {} ms, result={}, presence={}, mode={}, {} skipped ({} us of footprint checks)",
            job.status(), job.steps(), job.level().getServer().getTickCount() - startTick,
            job.workNanos() / 1_000_000, job.candidates(), job.confirmations(),
            job.confirmNanos() / 1_000_000, job.longestStepNanos() / 1_000_000,
            job.status() == SearchJob.Status.FOUND ? job.result() : "none",
            job.presence(), job.mode(), job.skips().size(), job.footprintNanos() / 1_000);
        for (String skip : job.skips()) {
            MNapBase.LOGGER.info("compass result: skipped {}", skip);
        }
        handOver(job, playerId, jobId, key, ThaumaturgicCompass.TrackType.Structure,
            job.mode() == SearchJob.Mode.NEW_ONLY, target);
    }

    // The same for a biome job.
    private static void deliverBiome(BiomeSearchJob job, UUID playerId, UUID jobId, ResourceLocation key,
            int startTick) {
        MNapBase.LOGGER.info("compass result: biome {} after {} steps over {} ticks, {} ms of work, {} columns, longest step {} ms, result={}, {}",
            job.status(), job.steps(), job.level().getServer().getTickCount() - startTick,
            job.workNanos() / 1_000_000, job.columns(), job.longestStepNanos() / 1_000_000,
            job.status() == SearchJob.Status.FOUND ? job.result() : "none", job.checkSummary());
        handOver(job, playerId, jobId, key, ThaumaturgicCompass.TrackType.Biome, job.newOnly(),
            job.status() == SearchJob.Status.FOUND ? CompassTarget.biome(job.result()) : null);
    }

    // Either kind: find the player and the tagged compass, check the result still fits it, and write it.
    private static void handOver(PacedSearch job, UUID playerId, UUID jobId, ResourceLocation key,
            ThaumaturgicCompass.TrackType type, boolean newOnly, CompassTarget target) {
        Running current = running.get(playerId);
        if (current != null && current.job() == job) {
            running.remove(playerId);
        }

        ServerPlayer player = job.level().getServer().getPlayerList().getPlayer(playerId);
        if (player == null) {
            MNapBase.LOGGER.info("compass delivery: player offline, result dropped");
            return;
        }
        ItemStack stack = findTagged(player, jobId);
        if (stack == null) {
            MNapBase.LOGGER.info("compass delivery: compass not found, result dropped");
            return;
        }
        stack.getTag().remove(JOB_TAG);
        // Stale-result guard: the compass may track something else by now (MagiChem's Traveller's Compass
        // switching slots).
        if (ThaumaturgicCompass.getTrackType(stack) != type
                || !key.equals(ThaumaturgicCompass.getTrackedID(stack))) {
            MNapBase.LOGGER.info("compass delivery: compass now tracks {}, result for {} dropped",
                ThaumaturgicCompass.getTrackedID(stack), key);
            return;
        }
        // The same for the mode: a result found in one mode isn't written to a compass switched to the other.
        if (isNewOnly(stack, type) != newOnly) {
            MNapBase.LOGGER.info("compass delivery: compass switched to {} during the search, result for {} dropped",
                newOnly ? "New Generation and Existing Chunks" : "New Generation Only", key);
            return;
        }
        if (job.status() == SearchJob.Status.FOUND) {
            player.sendSystemMessage(Component.translatable("item.mna.thaumaturgic_compass.search_success"));
            TargetHandoff.offer(job.level().dimension(), job.result(), key, target);
            // setTrackedPosition switches the mode off; put it back, as MnA does for its own searches.
            boolean mode = ThaumaturgicCompass.getTrackMode(stack);
            ThaumaturgicCompass.setTrackedPosition(stack, job.level().dimension(), job.result(), key, type);
            stack.getTag().putBoolean(ThaumaturgicCompass.trackingMode, mode);
            MinecraftForge.EVENT_BUS.post(new CompassTargetDeliveredEvent(player, stack, key, job.result()));
        } else {
            player.sendSystemMessage(Component.translatable("item.mna.thaumaturgic_compass.search_fail"));
        }
    }

    // Ends a running search early: no result, no message, and the compass drops the tag.
    private static void cancel(ServerPlayer player, Running search) {
        SearchScheduler.cancel(search.job());
        running.remove(player.getUUID());
        ItemStack stack = findTagged(player, search.jobId());
        if (stack != null) {
            stack.getTag().remove(JOB_TAG);
        }
        MNapBase.LOGGER.info("compass search: cancelled the search for {} after {} steps",
            search.key(), search.job().steps());
    }

    // Running searches hold their ServerLevel, and single-player reuses this map in the next world.
    // TargetHandoff's slot is emptied for the same reason.
    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        running.clear();
        TargetHandoff.clear();
    }

    // A player who logs out takes their search along: it's cancelled, and the compass loses its tag.
    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            Running search = running.get(player.getUUID());
            if (search != null) {
                cancel(player, search);
            }
        }
    }

    // The stack carrying this job's tag: anywhere in the inventory, or on the cursor.  Null if it's gone.
    private static ItemStack findTagged(ServerPlayer player, UUID jobId) {
        Inventory inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (hasJob(inventory.getItem(i), jobId)) {
                return inventory.getItem(i);
            }
        }
        ItemStack carried = player.containerMenu.getCarried();
        return hasJob(carried, jobId) ? carried : null;
    }

    // True when the stack carries this exact search's tag.
    private static boolean hasJob(ItemStack stack, UUID jobId) {
        CompoundTag tag = stack.getTag();
        return tag != null && tag.hasUUID(JOB_TAG) && tag.getUUID(JOB_TAG).equals(jobId);
    }
}
