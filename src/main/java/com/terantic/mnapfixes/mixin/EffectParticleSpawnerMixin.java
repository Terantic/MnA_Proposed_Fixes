package com.terantic.mnapfixes.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mna.effects.particles.EffectParticleSpawner;

import net.minecraftforge.event.entity.living.LivingEvent;

// In single-player this handler runs for the client's entities and for the integrated server's, on two threads,
// and both write its static WAS_ON_GROUND.  That's a plain WeakHashMap, which isn't safe for two threads.
// Particles are only made on the client side, so the server side can leave at once.
@Mixin(value = EffectParticleSpawner.class, remap = false)
public abstract class EffectParticleSpawnerMixin {

    @Inject(method = "onLivingTick", at = @At("HEAD"), cancellable = true)
    private static void mnapfixes$clientSideOnly(LivingEvent.LivingTickEvent event, CallbackInfo ci) {
        if (!event.getEntity().level().isClientSide()) {
            ci.cancel();
        }
    }
}
