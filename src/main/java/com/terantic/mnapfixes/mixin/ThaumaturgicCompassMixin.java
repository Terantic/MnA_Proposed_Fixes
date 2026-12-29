package com.terantic.mnapfixes.mixin;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mna.items.artifice.ThaumaturgicCompass;
import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.api.CompassTarget;
import com.terantic.mnapfixes.api.CompassTargetDeliveredEvent;
import com.terantic.mnapfixes.config.MnapConfig;
import com.terantic.mnapfixes.search.CompassSearches;
import com.terantic.mnapfixes.search.MnaSearches;
import com.terantic.mnapfixes.search.StructureTargets;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.CompassItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.registries.ForgeRegistries;

// Fixes and additions to MnA's ThaumaturgicCompass.  MagiChem's Traveller's Compass has these too.
// Three bug fixes (the tracking mode reset by every result, biome results saved as Structure, block
// clicks swallowed by useOn), routing searches to the paced engine, writing the true target, and the
// Biome compass's "New Generation Only" toggle and tooltip.
@Mixin(value = ThaumaturgicCompass.class, remap = false)
public abstract class ThaumaturgicCompassMixin {

    // Every result is written here: MnA's compass searches, the ritual's new compass, and the paced engine's.
    // MnA has just written a fresh LodestonePos.  Work out the true target behind it and add it inside.  Any
    // later setTrackedPosition replaces LodestonePos, and the target with it.
    @Inject(method = "setTrackedPosition", at = @At("RETURN"))
    private static void mnapfixes$writeTarget(ItemStack stack, ResourceKey<Level> dimension, BlockPos pos,
            ResourceLocation key, ThaumaturgicCompass.TrackType type, CallbackInfo ci) {
        try {
            CompassTarget target = StructureTargets.forResult(dimension, pos, key, type);
            CompoundTag tag = stack.getTag();
            if (target == null || tag == null || !tag.contains(CompassItem.TAG_LODESTONE_POS, Tag.TAG_COMPOUND)) {
                MNapBase.LOGGER.info("compass target: none for {} at {}", key, pos.toShortString());
                return;
            }
            tag.getCompound(CompassItem.TAG_LODESTONE_POS).put(CompassTarget.TAG, target.toTag());
            MNapBase.LOGGER.info("compass target: wrote {} {} for {}",
                target.yQuality(), target.pos().toShortString(), key);
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("compass target: write failed for {}", key, e);
        }
    }

    // MnA's 'useOn' returns SUCCESS but does nothing.  This is why right-clicks on blocks failed: a use while
    // aiming at a block never reached use() (no search, no mode toggle).  PASS lets use() run.
    @Inject(method = "useOn", at = @At("HEAD"), cancellable = true, remap = true)
    private void mnapfixes$passBlockClicks(UseOnContext context, CallbackInfoReturnable<InteractionResult> cir) {
        cir.setReturnValue(InteractionResult.PASS);
    }

    // A plain use on a Biome compass toggles "New Generation Only", as MnA's use does for Structure
    // compasses (bytecode offsets 92-137 of use() in MnA 3.1.11, the same calls).  For a Biome compass MnA's
    // own body then goes straight to its return (offset 140), so this runs first and lets MnA return as usual.
    // Server side only, as MnA's toggle is, and only while the server config's biomeNewMode.enabled is on.
    @Inject(method = "use", at = @At("HEAD"), remap = true)
    private void mnapfixes$toggleBiomeMode(Level level, Player player, InteractionHand hand,
            CallbackInfoReturnable<InteractionResultHolder<ItemStack>> cir) {
        if (!MnapConfig.biomeNewModeEnabled() || level.isClientSide() || player.isCrouching()) {
            return;
        }
        ItemStack stack = player.getItemInHand(hand);
        if (ThaumaturgicCompass.getTrackType(stack) != ThaumaturgicCompass.TrackType.Biome) {
            return;
        }
        boolean mode = !ThaumaturgicCompass.getTrackMode(stack);
        stack.getOrCreateTag().putBoolean(ThaumaturgicCompass.trackingMode, mode);
        player.sendSystemMessage(Component.translatable("item.mna.thaumaturgic_compass.mode_changed"));
        MNapBase.LOGGER.info("compass mode: {} set {} ({}) to {}", player.getGameProfile().getName(),
            ForgeRegistries.ITEMS.getKey(stack.getItem()), ThaumaturgicCompass.getTrackedID(stack),
            mode ? "New Generation Only" : "New Generation and Existing Chunks");
    }

    // A Biome compass's tooltip ends with MnA's mode line and hint (bytecode offsets 50-120 of appendHoverText).
    // MagiChem's Traveller's Compass adds its own lines first and then calls MnA's appendHoverText, so MnA's two
    // lines are the last two on both compasses.
    // biomeNewMode.enabled on: the hint becomes MnA's Structure hint text, which says a plain use changes the mode.
    // Off: every search runs in normal mode, so a stored "New Generation Only" shows MnA's other mode line
    // (the stored flag is kept).  Only those exact lines are replaced.
    @Inject(method = "appendHoverText", at = @At("RETURN"), remap = true)
    private void mnapfixes$biomeModeTooltip(ItemStack stack, Level level, List<Component> tooltip, TooltipFlag flag,
            CallbackInfo ci) {
        if (tooltip.isEmpty() || ThaumaturgicCompass.getTrackType(stack) != ThaumaturgicCompass.TrackType.Biome) {
            return;
        }
        int last = tooltip.size() - 1;
        if (tooltip.get(last).getContents() instanceof TranslatableContents hint
                && "item.mna.thaumaturgic_compass.mode_hint_biome".equals(hint.getKey())) {
            if (MnapConfig.biomeNewModeEnabled()) {
                tooltip.set(last, Component.translatable("item.mna.thaumaturgic_compass.mode_hint_structure"));
            } else if (last > 0 && tooltip.get(last - 1).getContents() instanceof TranslatableContents mode
                    && "item.mna.thaumaturgic_compass.mode_new".equals(mode.getKey())) {
                tooltip.set(last - 1, Component.translatable("item.mna.thaumaturgic_compass.mode_existing"));
            }
        }
    }

    // We use this to use our paced engine search (structure edition).  MnA's own search runs when the engine
    // refuses it.
    @Inject(method = "search_structure", at = @At("HEAD"), cancellable = true)
    private static void mnapfixes$onSearchStructure(ServerPlayer player, ItemStack stack, boolean skipGeneratedChunks,
            CallbackInfo ci) {
        if (!skipGeneratedChunks || MnaSearches.isSearching(player)
                || ThaumaturgicCompass.getTrackType(stack) != ThaumaturgicCompass.TrackType.Structure) {
            return;
        }
        try {
            ResourceLocation key = ThaumaturgicCompass.getTrackedID(stack);
            MNapBase.LOGGER.info("compass search: {} with {}, key={}, newOnly={}, origin={}",
                player.getGameProfile().getName(), ForgeRegistries.ITEMS.getKey(stack.getItem()),
                key, skipGeneratedChunks, BlockPos.containing(player.position()));
            if (CompassSearches.start(player, stack, skipGeneratedChunks)) {
                ci.cancel();
            }
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("compass route: MnA (routing failed)", e);
        }
    }

    // We use this to use our paced engine search (biome edition).  MnA's own search runs when the engine
    // refuses it.
    @Inject(method = "search_biome", at = @At("HEAD"), cancellable = true)
    private static void mnapfixes$onSearchBiome(ServerPlayer player, ItemStack stack, CallbackInfo ci) {
        if (!MnapConfig.biomeNewModeEnabled() || !ThaumaturgicCompass.getTrackMode(stack)
                || MnaSearches.isSearching(player)
                || ThaumaturgicCompass.getTrackType(stack) != ThaumaturgicCompass.TrackType.Biome) {
            return;
        }
        try {
            MNapBase.LOGGER.info("compass search: {} with {}, key={}, biome, newOnly={}, origin={}",
                player.getGameProfile().getName(), ForgeRegistries.ITEMS.getKey(stack.getItem()),
                ThaumaturgicCompass.getTrackedID(stack), ThaumaturgicCompass.getTrackMode(stack),
                player.blockPosition());
            if (CompassSearches.startBiome(player, stack)) {
                ci.cancel();
            }
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("compass route: MnA (routing failed)", e);
        }
    }

    // MnA's own search has just started.  Remember it under the player's ID, so it can be ended when they leave.
    @ModifyExpressionValue(method = "search_structure", at = @At(value = "INVOKE",
        target = "Lcom/mna/rituals/effects/WorldUtils;locateStructureAsync(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/resources/ResourceLocation;Z)Ljava/util/concurrent/CompletableFuture;"))
    private static CompletableFuture<BlockPos> mnapfixes$trackStructureSearch(CompletableFuture<BlockPos> search,
            ServerPlayer player) {
        MnaSearches.trackFor(player, search);
        return search;
    }

    // The same for biomes.
    @ModifyExpressionValue(method = "search_biome", at = @At(value = "INVOKE",
        target = "Lcom/mna/rituals/effects/WorldUtils;locateBiomeAsync(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/resources/ResourceLocation;)Ljava/util/concurrent/CompletableFuture;"))
    private static CompletableFuture<BlockPos> mnapfixes$trackBiomeSearch(CompletableFuture<BlockPos> search,
            ServerPlayer player) {
        MnaSearches.trackFor(player, search);
        return search;
    }

    // finishSearch writes to the ItemStack object from the click.  If the compass has moved since then, hand it
    // the object the player has now.  A miss needs no compass, only the message.
    @ModifyVariable(method = "finishSearch", at = @At("HEAD"), argsOnly = true)
    private static ItemStack mnapfixes$followCompass(ItemStack held, ServerPlayer player, ItemStack stack,
            ServerLevel level, BlockPos pos, ResourceLocation key, ThaumaturgicCompass.TrackType type) {
        return pos == null ? held : MnaSearches.findMoved(player, held, key, type);
    }

    // MnA has written its result and put the compass's mode back.  Tell other mods, as CompassSearches does for
    // the paced engine's results.  The player is looked up again: one who died during the search, or came back
    // from the End, is a new object.
    @Inject(method = "finishSearch", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/nbt/CompoundTag;putBoolean(Ljava/lang/String;Z)V",
        shift = At.Shift.AFTER, remap = true))
    private static void mnapfixes$postDelivered(ServerPlayer player, ItemStack stack, ServerLevel level, BlockPos pos,
            ResourceLocation key, ThaumaturgicCompass.TrackType type, CallbackInfo ci) {
        ServerPlayer current = player.server.getPlayerList().getPlayer(player.getUUID());
        MinecraftForge.EVENT_BUS.post(new CompassTargetDeliveredEvent(current == null ? player : current,
            stack, key, pos));
    }
}
