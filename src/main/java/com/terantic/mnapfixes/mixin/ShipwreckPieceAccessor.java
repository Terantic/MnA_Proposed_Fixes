package com.terantic.mnapfixes.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.world.level.levelgen.structure.structures.ShipwreckPieces;

// This is just to see which flavor of shipwreck we have.  Minecraft bizarreness.
@Mixin(ShipwreckPieces.ShipwreckPiece.class)
public interface ShipwreckPieceAccessor {
    // true for shipwreck_beached: set on the surface, not the sea floor.
    @Accessor("isBeached")
    boolean mnapfixes$isBeached();
}
