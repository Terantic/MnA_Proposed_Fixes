package com.terantic.mnapfixes.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.world.level.levelgen.structure.ScatteredFeaturePiece;

// The ground height a single-piece vanilla structure (a ScatteredFeaturePiece, such as a desert pyramid or
// swamp hut) was placed on.  We use this to get exact Y-coords.
@Mixin(ScatteredFeaturePiece.class)
public interface ScatteredFeaturePieceAccessor {
    // -1 until the piece is first placed; then the ground height it was moved to (saved as HPos).
    @Accessor("heightPosition")
    int mnapfixes$getHeightPosition();
}
