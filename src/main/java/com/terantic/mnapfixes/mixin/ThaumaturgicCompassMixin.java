package com.terantic.mnapfixes.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mna.items.artifice.ThaumaturgicCompass;

import net.minecraft.nbt.CompoundTag;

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

}
