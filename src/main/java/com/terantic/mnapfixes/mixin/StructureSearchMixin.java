package com.terantic.mnapfixes.mixin;

import java.util.concurrent.CompletableFuture;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;

import net.minecraft.core.BlockPos;

// MnA's structure search stops early only when the server stops.  Completing its future from outside (see
// MnaSearches) delivers the answer, but the search would keep testing candidates and loading chunks for nobody.
// These two hooks make it stop when its future is done.  The class is private, so it's named by a string.
@Mixin(targets = "com.mna.rituals.effects.WorldUtils$StructureSearch", remap = false)
public abstract class StructureSearchMixin {

    @Shadow
    @Final
    private CompletableFuture<BlockPos> result;

    // The two server-thread steps.  Each one queues the next, so returning here ends the chain.
    @Inject(method = {"nextSpreadStep", "verifyInOrder"}, at = @At("HEAD"), cancellable = true)
    private void mnapfixes$stopWhenEnded(CallbackInfo ci) {
        if (this.result.isDone()) {
            ci.cancel();
        }
    }

    // The off-thread scan goes on while the server runs.  Now it also needs somebody waiting for the answer.
    @ModifyExpressionValue(method = "scanRings",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;isRunning()Z", remap = true))
    private boolean mnapfixes$stopScanning(boolean serverRunning) {
        return serverRunning && !this.result.isDone();
    }
}
