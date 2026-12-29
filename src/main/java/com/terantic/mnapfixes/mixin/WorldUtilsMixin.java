package com.terantic.mnapfixes.mixin;

import java.util.concurrent.CompletableFuture;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.mna.rituals.effects.WorldUtils;
import com.terantic.mnapfixes.search.MnaSearches;

import net.minecraft.core.BlockPos;

// Every MnA search starts in one of these two methods, whoever asked for it.  Remember what they return,
// so an unfinished search can be ended when the server stops.
@Mixin(value = WorldUtils.class, remap = false)
public abstract class WorldUtilsMixin {

    @Inject(method = {"locateStructureAsync", "locateBiomeAsync"}, at = @At("RETURN"))
    private static void mnapfixes$trackSearch(CallbackInfoReturnable<CompletableFuture<BlockPos>> cir) {
        MnaSearches.track(cir.getReturnValue());
    }
}
