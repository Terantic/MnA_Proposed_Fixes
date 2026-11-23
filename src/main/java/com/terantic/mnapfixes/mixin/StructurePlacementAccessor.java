package com.terantic.mnapfixes.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.core.Vec3i;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;

@Mixin(StructurePlacement.class)
public interface StructurePlacementAccessor {
    // What getLocatePos adds to the start chunk's corner: [0,0,0] for most sets, [9,0,9] for buried treasure.
    @Invoker("locateOffset")
    Vec3i mnapfixes$locateOffset();
}
