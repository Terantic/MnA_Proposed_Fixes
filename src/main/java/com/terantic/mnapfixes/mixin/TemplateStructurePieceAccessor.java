package com.terantic.mnapfixes.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

// More Minecraft nonsense.  A template piece keeps its template, position and settings private; StructureTargets
// reads them to rebuild the piece's real box, and PlacementEstimate to find the Y of shipwrecks, ocean ruins and
// igloos, which sit at a placeholder height until they are placed.
@Mixin(TemplateStructurePiece.class)
public interface TemplateStructurePieceAccessor {
    // e.g. "minecraft:igloo/top"
    @Accessor("templateName")
    String mnapfixes$getTemplateName();

    // Where the template is placed from; Y 90 is vanilla's placeholder until placement (saved as TPX/TPY/TPZ).
    @Accessor("templatePosition")
    BlockPos mnapfixes$getTemplatePosition();

    // The template itself: its size, unrotated.
    @Accessor("template")
    StructureTemplate mnapfixes$getTemplate();

    // The rotation, mirror and pivot the template is placed with.
    @Accessor("placeSettings")
    StructurePlaceSettings mnapfixes$getPlaceSettings();
}
