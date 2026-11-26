package com.terantic.mnapfixes.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.search.CompassSearches;
import com.terantic.mnapfixes.api.CompassTarget;
import com.terantic.mnapfixes.search.TargetHandoff;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mna.items.artifice.ThaumaturgicCompass;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.InteractionResult;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.CompassItem;
import net.minecraft.world.level.Level;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.item.TooltipFlag;

@Mixin(value = ThaumaturgicCompass.class, remap = false )
public abstract class ThaumaturgicCompassMixin {

    @WrapOperation(
        method = "setTrackedPosition",
        at = @At(value = "INVOKE",
                 target = "Lnet/minecraft/nbt/CompoundTag;putBoolean(Ljava/lang/String;Z)V",
                 remap = true))

    private static void mnapfixes$keepTrackingMode(CompoundTag tag, String key, boolean value, Operation<Void> original) {
        if ("tracking_mode".equals(key))
            return;
        else
            original.call(tag, key, value);
    }

    // MnA has just written a fresh LodestonePos.  If a target was worked out for exactly this result,
    // add it inside.  Any later setTrackedPosition replaces LodestonePos, and the extension with it.
    @Inject(method = "setTrackedPosition", at = @At("RETURN"))
    private static void mnapfixes$writeTarget(ItemStack stack, ResourceKey<Level> dimension, BlockPos pos,
            ResourceLocation key, ThaumaturgicCompass.TrackType type, CallbackInfo ci) {
        try {
            CompassTarget target = TargetHandoff.take(dimension, pos, key);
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
    

    @ModifyArg(
        method = "search_biome",
        at = @At(value = "INVOKE",
             target = "Lcom/mna/items/artifice/ThaumaturgicCompass;setTrackedPosition(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/core/BlockPos;Lnet/minecraft/resources/ResourceLocation;Lcom/mna/items/artifice/ThaumaturgicCompass$TrackType;)V"),
        index = 4)
    private static ThaumaturgicCompass.TrackType mnapfixes$biomeTrackType(ThaumaturgicCompass.TrackType type) {
        return ThaumaturgicCompass.TrackType.Biome;
    }

    @Inject(method = "useOn", at = @At("HEAD"), cancellable = true, remap = true)
    private void mnapfixes$passBlockClicks(UseOnContext context, CallbackInfoReturnable<InteractionResult> cir) {
        cir.setReturnValue(InteractionResult.PASS);
    }

    // A plain use on a Biome compass toggles "New Generation Only", as MnA's use does for Structure
    // compasses (offsets 92-137, the same calls).  For a Biome compass MnA's own body then goes straight to its
    // return (offset 140), so this runs first and lets MnA return as usual.  Server side only, as MnA's toggle.
    @Inject(method = "use", at = @At("HEAD"), remap = true)
    private void mnapfixes$toggleBiomeMode(Level level, Player player, InteractionHand hand,
            CallbackInfoReturnable<InteractionResultHolder<ItemStack>> cir) {
        if (!CompassSearches.BIOME_NEW_MODE || level.isClientSide() || player.isCrouching()) {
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

    // While the switch is on, a Biome compass's hint says what a plain use now does,
    // in MnA's own Structure hint text.  MnA's tooltip ends with the hint (offsets 84-120); MagiChem's
    // Traveller's Compass adds its lines first and calls this method last, so at RETURN the hint is the last
    // line on both.  Only that exact line is replaced.
    @Inject(method = "appendHoverText", at = @At("RETURN"), remap = true)
    private void mnapfixes$biomeModeHint(ItemStack stack, Level level, List<Component> tooltip, TooltipFlag flag,
            CallbackInfo ci) {
        if (!CompassSearches.BIOME_NEW_MODE || tooltip.isEmpty()
                || ThaumaturgicCompass.getTrackType(stack) != ThaumaturgicCompass.TrackType.Biome) {
            return;
        }
        int last = tooltip.size() - 1;
        if (tooltip.get(last).getContents() instanceof TranslatableContents hint
                && "item.mna.thaumaturgic_compass.mode_hint_biome".equals(hint.getKey())) {
            tooltip.set(last, Component.translatable("item.mna.thaumaturgic_compass.mode_hint_structure"));
        }
    }

    @Inject(method = "search_structure", at = @At("HEAD"), cancellable = true)
    private static void mnapfixes$onSearchStructure(ServerPlayer player, ItemStack stack, boolean skipGeneratedChunks, CallbackInfo ic) {
        if (ThaumaturgicCompass.getTrackType(stack) != ThaumaturgicCompass.TrackType.Structure) {
            return;
        }
        try {
            ResourceLocation key = ThaumaturgicCompass.getTrackedID(stack);
            MNapBase.LOGGER.info("compass search: {} with {}, key={}, newOnly={}, origin={}",
                player.getGameProfile().getName(), ForgeRegistries.ITEMS.getKey(stack.getItem()),
                key, skipGeneratedChunks, BlockPos.containing(player.position()));
            if (CompassSearches.start(player, stack, skipGeneratedChunks)) {
                ic.cancel();
            }
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("compass route: MnA (routing failed)", e);
        }
    }

    @Inject(method = "search_biome", at = @At("HEAD"), cancellable = true)
    private static void mnapfixes$onSearchBiome(ServerPlayer player, ItemStack stack, CallbackInfo ci) {
        if (ThaumaturgicCompass.getTrackType(stack) != ThaumaturgicCompass.TrackType.Biome) {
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
}
