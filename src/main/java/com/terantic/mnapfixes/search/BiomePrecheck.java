package com.terantic.mnapfixes.search;

import java.util.Map;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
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
        if (found == null) {
            this.offset = 0;
            this.applies = false;
            this.reason = "type " + BuiltInRegistries.STRUCTURE_TYPE.getKey(structure.type()) + " has no fixed biome point";
        } else {
            this.offset = found;
            this.applies = true;
            this.reason = "biome point at block offset " + found;
        }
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

    
}
