package com.terantic.mnapfixes.mixin;

import java.util.Optional;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mna.items.artifice.ThaumaturgicCompass;
import com.terantic.mnapfixes.api.CompassTarget;
import com.terantic.mnapfixes.api.CompassTargets;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

// With this mixin, MnA's own Thaumaturgic Compass needle (the anonymous ClampedItemPropertyFunction that
// ManaAndArtifice.clientInit registers as "angle") points at the true target's X and Z when the
// compass has one: the same point MagiChem's Traveller's Compass uses. Client only.
@Mixin(targets = "com.mna.ManaAndArtifice$1")
public abstract class CompassNeedleMixin {

    @WrapOperation(
        method = "unclampedCall",
        at = @At(value = "INVOKE",
                 target = "Lcom/mna/items/artifice/ThaumaturgicCompass;getTrackedPosition(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/core/BlockPos;",
                 remap = false))
    private BlockPos mnapfixes$needleToTarget(ThaumaturgicCompass compass, ItemStack stack,
            ResourceKey<Level> dimension, Operation<BlockPos> original) {
        BlockPos pos = original.call(compass, stack, dimension);
        if (pos == null) {
            return null;
        }
        Optional<CompassTarget> target = CompassTargets.get(stack);
        if (target.isEmpty()) {
            return pos;
        }
        return new BlockPos(target.get().pos().getX(), pos.getY(), target.get().pos().getZ());
    }
}
