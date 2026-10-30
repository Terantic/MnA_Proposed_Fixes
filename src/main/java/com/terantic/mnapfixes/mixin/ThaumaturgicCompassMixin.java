package com.terantic.mnapfixes.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mna.items.artifice.ThaumaturgicCompass;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.context.UseOnContext;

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
}
