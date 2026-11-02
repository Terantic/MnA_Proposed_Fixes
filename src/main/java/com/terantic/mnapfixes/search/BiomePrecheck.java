package com.terantic.mnapfixes.search;

import java.util.Map;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.mojang.datafixers.util.Pair;

import com.terantic.mnapfixes.mixin.MultiNoiseBiomeSourceAccessor;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureType;

public class BiomePrecheck {

    private static final Map<StructureType<?>, Integer> SAMPLE_OFFSET = Map.of(
        StructureType.DESERT_PYRAMID, 8,
        StructureType.JUNGLE_TEMPLE, 8,
        StructureType.SWAMP_HUT, 8,
        StructureType.IGLOO, 8,
        StructureType.SHIPWRECK, 8,
        StructureType.OCEAN_RUIN, 8,
        StructureType.BURIED_TREASURE, 8,
        StructureType.OCEAN_MONUMENT, 8,
        StructureType.WOODLAND_MANSION, 7);

    private final Structure structure;
    private final BiomeSource biomeSource;
    private final Climate.Sampler sampler;
    private final int quartY;
    private final int offset;
    private final boolean applies;
    private final String reason;

    public BiomePrecheck(ServerLevel level, Structure structure) {
        this.structure = structure;
        this.biomeSource = level.getChunkSource().getGenerator().getBiomeSource();
        this.sampler = level.getChunkSource().randomState().sampler();
        this.quartY = QuartPos.fromBlock(level.getMaxBuildHeight() - 4);

        Integer found = SAMPLE_OFFSET.get(structure.type());
        String problem;
        if (found == null) {
            this.offset = 0;
            problem = "type " + BuiltInRegistries.STRUCTURE_TYPE.getKey(structure.type()) + " has no fixed biome point";
        } else {
            this.offset = found;
            problem = checkDepthLayout(biomeSource, structure);
        }
        this.applies = problem == null;
        this.reason = applies ? "biome point at block offset " + offset + ", depth layout ok" : problem;
    }
    public boolean applies() {
        return applies;
    }

    public String reason() {
        return reason;
    }

    public boolean rejects(ChunkPos chunk) {
        Holder<Biome> biome = biomeSource.getNoiseBiome(QuartPos.fromBlock(chunk.getBlockX(offset)), quartY,
                QuartPos.fromBlock(chunk.getBlockZ(offset)), sampler);
        return !structure.biomes().contains(biome);
    }

    private static String checkDepthLayout(BiomeSource source, Structure structure) {
        if (!(source instanceof MultiNoiseBiomeSource multiNoise)) {
            return "biome source " + source.getClass().getSimpleName() + " is not climate-based";
        }
        List<Pair<Climate.ParameterPoint, Holder<Biome>>> entries =
                ((MultiNoiseBiomeSourceAccessor) multiNoise).mnapfixes$parameters().values();
        
        Set<Climate.Parameter> structureDepths = new HashSet<>();
        for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : entries) {
            if (structure.biomes().contains(entry.getSecond())) {
                structureDepths.add(entry.getFirst().depth());
            }
        }
        if (structureDepths.isEmpty()) {
            return "none of its biomes are in this dimension's biome table";
        }
        if (structureDepths.size() > 1) {
            return "its biomes u se " + structureDepths.size() + " depth ranges";
        }

        Climate.Parameter surface = structureDepths.iterator().next();
        for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : entries) {
            Climate.Parameter depth = entry.getFirst().depth();
            if (!depth.equals(surface) && depth.min() < surface.max()) {
                return "depth range " + describe(depth) + 
                 " is not entirely deeper than " + describe(surface);
            }
        }
        return null;
    }

    private static String describe(Climate.Parameter range) {
        return "[" + Climate.unquantizeCoord(range.min()) + ", " + Climate.unquantizeCoord(range.max()) + "]";
    }

    
}
