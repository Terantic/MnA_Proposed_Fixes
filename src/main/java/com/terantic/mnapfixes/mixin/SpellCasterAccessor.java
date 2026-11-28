package com.terantic.mnapfixes.mixin;

import java.util.ArrayList;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import com.mna.spells.SpellAdjuster;
import com.mna.spells.SpellCaster;

// MnA's private list of spell adjusters.  I only use this for debuggers.
// I was trying to pin down a crash cause--I did find it too.  I've kept this
// in just in case.  The debug commands use it: /mnapfixes adjusters counts the
// list, and /mnapfixes adjusterrace reproduces the race that SpellCasterMixin fixes.
@Mixin(value = SpellCaster.class, remap = false)
public interface SpellCasterAccessor {
    // Just taking a look-see: the live list.
    @Accessor("_adjusters")
    static ArrayList<SpellAdjuster> mnapfixes$getAdjusters() {
        throw new AssertionError();
    }

    // Replaces the list; adjusterrace uses it to take its test entries out again.
    @Accessor("_adjusters")
    static void mnapfixes$setAdjusters(ArrayList<SpellAdjuster> adjusters) {
        throw new AssertionError();
    }
}
