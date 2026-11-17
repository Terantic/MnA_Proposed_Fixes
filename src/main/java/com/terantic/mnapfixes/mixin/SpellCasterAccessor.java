package com.terantic.mnapfixes.mixin;

import java.util.ArrayList;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import com.mna.spells.SpellAdjuster;
import com.mna.spells.SpellCaster;

@Mixin(value = SpellCaster.class, remap = false)
public interface SpellCasterAccessor {
    // Just taking a look-see to force the crash
    @Accessor("_adjusters")
    static ArrayList<SpellAdjuster> mnapfixes$getAdjusters() {
        throw new AssertionError();
    }

    @Accessor("_adjusters")
    static void mnapfixes$setAdjusters(ArrayList<SpellAdjuster> adjusters) {
        throw new AssertionError();
    }
    
}
