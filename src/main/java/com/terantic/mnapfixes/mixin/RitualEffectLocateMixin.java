package com.terantic.mnapfixes.mixin;

import java.util.concurrent.CompletableFuture;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mna.api.rituals.IRitualContext;
import com.mna.rituals.effects.RitualEffectLocate;
import com.terantic.mnapfixes.visual.RitualVisuals;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

// The Ritual of Locating starts its search here and is over right after.  Take the search it started, so the
// ritual's centre can show that something is still going on, and how it ended.
@Mixin(value = RitualEffectLocate.class, remap = false)
public abstract class RitualEffectLocateMixin {

    // One of these two calls runs, for a biome link or a structure link.  Both must be there, hence require = 2.
    // MnA has checked by now that the level is a ServerLevel.
    @ModifyExpressionValue(method = "applyRitualEffect", require = 2, at = {
        @At(value = "INVOKE", target = "Lcom/mna/rituals/effects/WorldUtils;locateBiomeAsync(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/resources/ResourceLocation;)Ljava/util/concurrent/CompletableFuture;"),
        @At(value = "INVOKE", target = "Lcom/mna/rituals/effects/WorldUtils;locateStructureAsync(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/resources/ResourceLocation;Z)Ljava/util/concurrent/CompletableFuture;")
    })
    private CompletableFuture<BlockPos> mnapfixes$showSearch(CompletableFuture<BlockPos> search,
            IRitualContext context) {
        RitualVisuals.begin(search, (ServerLevel) context.getLevel(), context.getCenter().immutable());
        return search;
    }
}
