package com.terantic.mnapfixes.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.world.level.levelgen.structure.ScatteredFeaturePiece;

@Mixin(ScatteredFeaturePiece.class)
public interface ScatteredFeaturePieceAccessor {
    // -1 until the piece is first placed; then the ground height it was moved to (saved as HPos).
    @Accessor("heightPosition")
    int mnapfixes$getHeightPosition();
}
