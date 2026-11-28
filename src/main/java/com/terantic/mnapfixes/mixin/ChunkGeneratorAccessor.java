package com.terantic.mnapfixes.mixin;

import java.util.Set;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import com.mojang.datafixers.util.Pair;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;

// Opens vanilla's private ChunkGenerator.getStructureGeneratingAt, the per-candidate check
// inside findNearestMapStructure.  SearchJob calls it directly, so each candidate it can't
// decide itself is judged by vanilla's own check.
@Mixin(ChunkGenerator.class)
public interface ChunkGeneratorAccessor {
    // Vanilla's per-candidate check: presence check, chunk load to STRUCTURE_STARTS, skip-known's reference claim.
    @Invoker("getStructureGeneratingAt")
    static Pair<BlockPos, Holder<Structure>> mnapfixes$getStructureGeneratingAt(Set<Holder<Structure>> structures,
            LevelReader level, StructureManager structureManager, boolean skipKnown, StructurePlacement placement,
            ChunkPos chunk) {
        throw new AssertionError();
    }
}
