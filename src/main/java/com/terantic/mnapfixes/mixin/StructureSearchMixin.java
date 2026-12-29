package com.terantic.mnapfixes.mixin;

import java.util.concurrent.CompletableFuture;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import com.terantic.mnapfixes.search.FootprintCheck;
import com.terantic.mnapfixes.visual.RitualVisuals;

import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;

// MnA's structure search stops early only when the server stops.  Completing its future from outside (see
// MnaSearches) delivers the answer, but the search would keep testing candidates and loading chunks for nobody.
// The first two hooks make it stop when its future is done.  The class is private, so it's named by a string.
@Mixin(targets = "com.mna.rituals.effects.WorldUtils$StructureSearch", remap = false)
public abstract class StructureSearchMixin {

    @Shadow
    @Final
    private CompletableFuture<BlockPos> result;

    @Shadow
    @Final
    private MinecraftServer server;

    @Shadow
    @Final
    private ServerLevel level;

    @Shadow
    @Final
    private Holder<Structure> structure;

    // How far out the scan is.  Only the scan's own thread changes it.
    @Shadow
    private int nextRing;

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
    
    // The scan takes a few rings at a time and is about to test the next ones.  If a Ritual of Locating is waiting
    // for this search, show how far it has come.  This is MnA's own thread, so the drawing is handed to the server's.
    @Inject(method = "scanRings", at = @At(value = "INVOKE",
        target = "Lcom/mna/rituals/effects/WorldUtils$StructureSearch;prefilter(Ljava/util/List;)Ljava/util/List;"))
    private void mnapfixes$showProgress(CallbackInfo ci) {
        int ring = this.nextRing - 1;
        this.server.tell(new TickTask(this.server.getTickCount(), () -> RitualVisuals.progress(this.result, ring)));
    }
    
    // "New Generation Only": MnA has found a structure and asks whether it may return it.  canBeReferenced only says
    // whether an earlier search has claimed the structure, not whether anyone has been there, so ask that instead.
    @WrapOperation(method = "verify", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/levelgen/structure/StructureStart;canBeReferenced()Z", remap = true))
    private boolean mnapfixes$nobodyHasBeenThere(StructureStart start, Operation<Boolean> original) {
        return FootprintCheck.test(this.level, this.structure, start.getChunkPos()).isNew();
    }

    // Right after a yes, MnA claims the structure so that no later search returns it.  Without the claim the compass
    // gives the same answer until somebody goes there, and explorer maps, which use the same claims, aren't affected.
    @WrapOperation(method = "verify", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/StructureManager;addReference(Lnet/minecraft/world/level/levelgen/structure/StructureStart;)V",
        remap = true))
    private void mnapfixes$claimNothing(StructureManager manager, StructureStart start, Operation<Void> original) {
    }
}
