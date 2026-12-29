package com.terantic.mnapfixes.search;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import com.mna.items.artifice.ThaumaturgicCompass;
import com.terantic.mnapfixes.MNapBase;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

// MnA's own searches (WorldUtils.locateStructureAsync and locateBiomeAsync) that haven't ended yet.
// MnA keeps no list of them, so nothing ends one when its player leaves or the server stops.  A ritual's
// reagents are lost that way, and the player's compass stays on "still searching".
// The fix is to complete MnA's own future with null, its "nothing found".  MnA's callbacks then do the
// tidying: the compass is free again, and the ritual drops its reagents.
// Server thread only: MnA starts every search there, and completes its result there.
@Mod.EventBusSubscriber(modid = MNapBase.MODID)
public final class MnaSearches {

    // Every unfinished search, rituals included.
    private static final Set<CompletableFuture<BlockPos>> unfinished = new HashSet<>();

    // A compass search, and the compass's mode when it started (true: "New Generation Only").
    private record CompassSearch(CompletableFuture<BlockPos> future, boolean mode) {}

    // The compass searches among them, by player.  MnA allows one per player.
    private static final Map<UUID, CompassSearch> byPlayer = new HashMap<>();

    // Remembers a search until it ends.  One that MnA answered at once is done already.
    public static void track(CompletableFuture<BlockPos> search) {
        if (search.isDone()) {
            return;
        }
        unfinished.add(search);
        search.whenComplete((pos, error) -> unfinished.remove(search));
    }

    // The same, for a compass search and its player.
    public static void trackFor(ServerPlayer player, ItemStack stack, CompletableFuture<BlockPos> future) {
        if (future.isDone()) {
            return;
        }
        UUID playerId = player.getUUID();
        CompassSearch search = new CompassSearch(future, ThaumaturgicCompass.getTrackMode(stack));
        byPlayer.put(playerId, search);
        future.whenComplete((pos, error) -> byPlayer.remove(playerId, search));
    }

    // True when this compass's mode is no longer the one the player's search started in.  Asked while the search is
    // handing over its result, so it is still in the map.
    public static boolean modeChanged(ServerPlayer player, ItemStack stack) {
        CompassSearch search = byPlayer.get(player.getUUID());
        return search != null && search.mode() != ThaumaturgicCompass.getTrackMode(stack);
    }

    // True while MnA is running a compass search for this player.
    public static boolean isSearching(ServerPlayer player) {
        return byPlayer.containsKey(player.getUUID());
    }

    // A player who leaves takes their compass search along.  Vanilla has marked them as disconnected by now,
    // so MnA sends no message.  A ritual goes on without its caster, as MnA designed it.
    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        CompassSearch search = byPlayer.get(event.getEntity().getUUID());
        if (search != null) {
            MNapBase.LOGGER.info("MnA search: {} left, ending their compass search",
                event.getEntity().getGameProfile().getName());
            search.future().complete(null);
        }
    }

    // This event comes before the worlds are saved, so the reagents a ritual drops here are saved with them.
    // The loop runs over a copy, because each search leaves the set as it completes.
    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        if (unfinished.isEmpty()) {
            return;
        }
        MNapBase.LOGGER.info("MnA search: server stopping, ending {} unfinished search(es)", unfinished.size());
        for (CompletableFuture<BlockPos> search : List.copyOf(unfinished)) {
            search.complete(null);
        }
    }
    
    // The compass a finished search should be written to.  MnA holds the ItemStack object from the click, but
    // moving a compass (mouse, shift-click, dropping it and picking it up) makes a new object and empties the old one,
    // and MnA then drops the result without a message.  The creative inventory also makes a new object, but
    // leaves the old one as it was, so there the held stack counts only if the player still has it.
    // Returns the held stack when nothing better turns up, and MnA decides as before.
    public static ItemStack findMoved(ServerPlayer searcher, ItemStack held, ResourceLocation key,
            ThaumaturgicCompass.TrackType type) {
        // Looked up again: a player who died during the search is a new object too.
        ServerPlayer player = searcher.server.getPlayerList().getPlayer(searcher.getUUID());
        boolean stillCompass = held.getItem() instanceof ThaumaturgicCompass;
        if (player == null || (stillCompass && !player.isCreative())) {
            return held;
        }
        List<ItemStack> stacks = new ArrayList<>();
        Inventory inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            stacks.add(inventory.getItem(i));
        }
        stacks.add(player.containerMenu.getCarried());

        ItemStack moved = null;
        for (ItemStack stack : stacks) {
            if (stillCompass && stack == held) {
                return held;
            }
            if (moved == null && stack.getItem() instanceof ThaumaturgicCompass
                    && ThaumaturgicCompass.getTrackType(stack) == type
                    && key.equals(ThaumaturgicCompass.getTrackedID(stack))) {
                moved = stack;
            }
        }
        if (moved == null) {
            return held;
        }
        MNapBase.LOGGER.info("MnA search: the compass for {} moved during its search, found it again", key);
        return moved;
    }
}
