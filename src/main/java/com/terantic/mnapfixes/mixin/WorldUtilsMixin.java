package com.terantic.mnapfixes.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.mna.rituals.effects.WorldUtils;
import com.terantic.mnapfixes.MNapBase;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;

@Mixin(value = WorldUtils.class, remap = false )
public abstract class WorldUtilsMixin {

    @Inject(method = "locateStructure(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/resources/ResourceLocation;Z)Lnet/minecraft/core/BlockPos;",
        at = @At("HEAD"))

    private static void mnapfixes$onLocateStructure(ServerLevel level, BlockPos origin, ResourceLocation structureId, boolean skipKnown, CallbackInfoReturnable<BlockPos> cir) {

        MNapBase.LOGGER.info("locateStructure: id={} origin={} skipKnown={} dim={}",
            structureId, origin, skipKnown, level.dimension().location());

    }
    
}
