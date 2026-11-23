package com.terantic.mnapfixes.mixin;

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
            MNapBase.LOGGER.info("compass search: {} with {}, key={}, biome, origin={}",
                player.getGameProfile().getName(), ForgeRegistries.ITEMS.getKey(stack.getItem()),
                ThaumaturgicCompass.getTrackedID(stack), player.blockPosition());
            if (CompassSearches.startBiome(player, stack)) {
                ci.cancel();
            }
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("compass route: MnA (routing failed)", e);
        }
    }
}
