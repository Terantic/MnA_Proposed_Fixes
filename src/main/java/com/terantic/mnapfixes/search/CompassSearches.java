package com.terantic.mnapfixes.search;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import com.mna.items.artifice.ThaumaturgicCompass;
import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.api.CompassTargetDeliveredEvent;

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
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;


// Rituals got the metered treatment.  Now the compasses do too!
@Mod.EventBusSubscriber(modid = MNapBase.MODID)
public final class CompassSearches {

    private static final String JOB_TAG = "mnapfixes_job";

    // What one player's running search is for.
    private record Running(SearchJob job, UUID jobId, ResourceLocation key, boolean skipKnown) {}

    // One running search per player!  Server thread only--identical to the scheduler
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

    // Start a paced search for this compass.  Returns false when MnA owns the search.
    public static boolean start(ServerPlayer player, ItemStack stack, boolean skipKnown) {
        ResourceLocation key = ThaumaturgicCompass.getTrackedID(stack);
        ServerLevel level = player.serverLevel();
        Holder<Structure> structure = route(level, key);
        if (structure == null) {
            return false;
        }
        UUID playerId = player.getUUID();
        Running previous = running.get(playerId);
        if (previous != null && hasJob(stack, previous.jobId())
                && previous.key().equals(key) && previous.skipKnown() == skipKnown) {
            // Accounting for expected player behavior.
            MNapBase.LOGGER.info("compass search: same search already running ({} ticks so far), click ignored",
                previous.job().steps());
            player.sendSystemMessage(Component.translatable("item.mna.thaumaturgic_compass.searching"));
            return true;
        }
        SearchJob job = new SearchJob(level, structure, SearchJob.soleRandomSpread(level, structure),
            BlockPos.containing(player.position()), 100, skipKnown);
        if (previous != null) {
            cancel(player, previous);
        }
        UUID jobId = UUID.randomUUID();
        stack.getOrCreateTag().putUUID(JOB_TAG, jobId);
        running.put(playerId, new Running(job, jobId, key, skipKnown));
        player.sendSystemMessage(Component.translatable("item.mna.thaumaturgic_compass.searching"));
        SearchScheduler.start(job, SearchJob.TICK_BUDGET_NANOS, SearchJob.HOLD_LIMIT_TICKS, done -> deliver(done, playerId, jobId, key));
        return true;
    }

    // Runs once, on the server thread when the schedulre finishes the job.
    private static void deliver(SearchJob job, UUID playerId, UUID jobId, ResourceLocation key) {
        MNapBase.LOGGER.info("compass result: {} after {} ticks, {} ms of work, {} candidates, {} confirmations ({} ms), longest step {} ms, result={}",
            job.status(), job.steps(), job.workNanos() / 1_000_000, job.candidates(), job.confirmations(),
            job.confirmNanos() / 1_000_000, job.longestStepNanos() / 1_000_000,
            job.status() == SearchJob.Status.FOUND ? job.result() : "none");
        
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
        // Stale-result guard: the compass may track something else by now (Traveller's Compass slot switch).
        if (ThaumaturgicCompass.getTrackType(stack) != ThaumaturgicCompass.TrackType.Structure
                || !key.equals(ThaumaturgicCompass.getTrackedID(stack))) {
            MNapBase.LOGGER.info("compass delivery: compass now tracks {}, result for {} dropped",
                ThaumaturgicCompass.getTrackedID(stack), key);
            return;
        }
        if (job.status() == SearchJob.Status.FOUND) {
            player.sendSystemMessage(Component.translatable("item.mna.thaumaturgic_compass.search_success"));
            ThaumaturgicCompass.setTrackedPosition(stack, job.level().dimension(), job.result(), key,
                ThaumaturgicCompass.TrackType.Structure);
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
        MNapBase.LOGGER.info("compass search: cancelled the search for {} after {} ticks",
            search.key(), search.job().steps());
    }

    // Running searches hold their ServerLevel, and single-player reuses this map in the next world.
    @SubscribeEvent 
    public static void onServerStopping(ServerStoppingEvent event) {
        running.clear();
    }

    @SubscribeEvent 
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            Running search = running.get(player.getUUID());
            if (search != null) {
                cancel(player, search);
            }
        }
    }

    // The stack carrying this jobs tag: anywhere in the inventory, or on the curser.  Null if it's gone.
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

    private static boolean hasJob(ItemStack stack, UUID jobId) {
        CompoundTag tag = stack.getTag();
        return tag != null && tag.hasUUID(JOB_TAG) && tag.getUUID(JOB_TAG).equals(jobId);
    }
    
}
