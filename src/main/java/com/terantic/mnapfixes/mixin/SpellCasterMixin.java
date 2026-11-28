package com.terantic.mnapfixes.mixin;

import java.util.ArrayList;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mna.spells.SpellCaster;

// This prevents a race condition that happens at load as MnA's registerAdjuster adds
// to a list with no lock.  Mods registering from several threads at startup
// can lose adjusters or crash the game.  This makes sure things *behave*.
@Mixin(value = SpellCaster.class, remap = false)
public abstract class SpellCasterMixin {

    @WrapOperation(
        method = {
            "registerAdjuster(Ljava/util/function/Predicate;Ljava/util/function/Consumer;)V",
            "registerAdjuster(Ljava/util/function/Predicate;Ljava/util/function/BiConsumer;)V"
        },
        at = @At(value = "INVOKE",
                 target = "Ljava/util/ArrayList;add(Ljava/lang/Object;)Z"),
        require = 2)
    private static boolean mnapfixes$lockedAdd(ArrayList<?> list, Object adjuster, Operation<Boolean> original) {
        boolean added;
        synchronized (list) {
            added = original.call(list, adjuster);
        }
        return added;
    }
}
