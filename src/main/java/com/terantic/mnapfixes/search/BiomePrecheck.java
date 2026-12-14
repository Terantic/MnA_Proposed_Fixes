package com.terantic.mnapfixes.search;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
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

import terrablender.worldgen.IExtendedParameterList;

// A cheap biome test that can reject a candidate chunk before vanilla's costly one.  Vanilla tests a structure's
// biome at its start position, at surface height, and finding that height costs a terrain column (milliseconds).
// This samples the same X/Z once at the top of the world instead, with no terrain (microseconds).  It's only used
// where that can't reject a chunk vanilla would accept: the start sits at a fixed spot in the chunk
// (SAMPLE_OFFSET), the structure's biomes share one depth range and every other range is entirely deeper
// (checkDepthLayout), and going up, the other climate values stay the same while the depth value never grows
// (checkClimateShape).  Then a structure biome that wins at the surface wins at the top too.
public class BiomePrecheck {

    // Structure types whose start, where vanilla tests the biome, sits at a fixed block offset in the start
    // chunk: the chunk middle (8) for most, 7 for the woodland mansion.  Jigsaw structures (villages, most
    // modded ones) test at their start piece, whose position varies, so they're left out.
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
    // The level's biome source and climate sampler, as worldgen uses them.
    private final BiomeSource biomeSource;
    private final Climate.Sampler sampler;
    // The sample height (see topQuartY), and this type's block offset in the chunk.
    private final int quartY;
    private final int offset;
    // Whether the check may be used for this structure in this level, and why or why not (for the logs).
    private final boolean applies;
    private final String reason;

    // Decides once per search whether the check applies: a listed type, a depth layout that passes, and a level
    // whose climate spot check passed.
    public BiomePrecheck(ServerLevel level, Structure structure) {
        this.structure = structure;
        this.biomeSource = level.getChunkSource().getGenerator().getBiomeSource();
        this.sampler = level.getChunkSource().randomState().sampler();
        this.quartY = topQuartY(level);

        Integer found = SAMPLE_OFFSET.get(structure.type());
        String problem;
        if (found == null) {
            this.offset = 0;
            problem = "type " + BuiltInRegistries.STRUCTURE_TYPE.getKey(structure.type()) + " has no fixed biome point";
        } else {
            this.offset = found;
            problem = checkDepthLayout(biomeSource, structure);
            if (problem == null) {
                problem = LevelCache.climateProblem(level);
            }
        }
        this.applies = problem == null;
        this.reason = applies ? "biome point at block offset " + offset + ", depth layout ok" : problem;
    }

    // When false, don't use rejects(): every candidate goes to vanilla.
    public boolean applies() {
        return applies;
    }

    // Why it applies or not, for the logs.
    public String reason() {
        return reason;
    }

    // True when the biome at the top of the world, above this chunk's start position, isn't one of the
    // structure's.  When applies() is true, vanilla would reject this chunk too.
    public boolean rejects(ChunkPos chunk) {
        Holder<Biome> biome = biomeSource.getNoiseBiome(QuartPos.fromBlock(chunk.getBlockX(offset)), quartY,
            QuartPos.fromBlock(chunk.getBlockZ(offset)), sampler);
        return !structure.biomes().contains(biome);
    }

    // Strict rule: one depth range for all the structure's biomes, and every other range in the biome table
    // entirely deeper (in practice, cave biomes).  Needs a climate-based biome source to read the table from.
    // Returns null when it holds, otherwise why not.  Vanilla's own overworld fails it: OverworldBiomeBuilder lists
    // every surface biome at depth 0 and again at depth 1, with the cave biomes in between, so in a vanilla-terrain
    // world the check stays off and vanilla tests every candidate.  Terralith's layout passes.
    private static String checkDepthLayout(BiomeSource source, Structure structure) {
        if (!(source instanceof MultiNoiseBiomeSource multiNoise)) {
            return "biome source " + source.getClass().getSimpleName() + " is not climate-based";
        }
        Climate.ParameterList<Holder<Biome>> table = ((MultiNoiseBiomeSourceAccessor) multiNoise).mnapfixes$parameters();
        // TerraBlender can split a dimension's biome table into regions, picked by X and Z.  This reads only the
        // dimension's own table, so with other regions present the rule can't be checked and the check stays off.
        if (table instanceof IExtendedParameterList<?> regions && regions.isInitialized() && regions.getTreeCount() > 1) {
            return "biome table split into " + regions.getTreeCount() + " TerraBlender regions";
        }
        List<Pair<Climate.ParameterPoint, Holder<Biome>>> entries = table.values();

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
            return "its biomes use " + structureDepths.size() + " depth ranges";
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

    // A climate range as datapacks write it, e.g. [0.15, 0.6].
    private static String describe(Climate.Parameter range) {
        return "[" + Climate.unquantizeCoord(range.min()) + ", " + Climate.unquantizeCoord(range.max()) + "]";
    }

    // Spot check behind the depth rule.  At a 4 x 4 grid of columns 4096 blocks apart, from the bottom of the
    // world up to the top sample: the other five climate values must not change, and the depth value must never
    // grow going up.  Returns null when every column passes, otherwise where it failed.  Runs once per level per
    // session through LevelCache.
    static String checkClimateShape(ServerLevel level) {
        Climate.Sampler sampler = level.getChunkSource().randomState().sampler();
        int topQuartY = topQuartY(level);
        int bottomQuartY = QuartPos.fromBlock(level.getMinBuildHeight());
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 4; j++) {
                int blockX = (2 * i - 3) * 2048;
                int blockZ = (2 * j - 3) * 2048;
                int quartX = QuartPos.fromBlock(blockX);
                int quartZ = QuartPos.fromBlock(blockZ);
                Climate.TargetPoint below = sampler.sample(quartX, bottomQuartY, quartZ);
                for (int quartY = bottomQuartY + 1; quartY <= topQuartY; quartY++) {
                    Climate.TargetPoint above = sampler.sample(quartX, quartY, quartZ);
                    if (above.temperature() != below.temperature()
                            || above.humidity() != below.humidity()
                            || above.continentalness() != below.continentalness()
                            || above.erosion() != below.erosion()
                            || above.weirdness() != below.weirdness()) {
                        return "climate changes with height" + atBlock(blockX, quartY, blockZ);
                    }
                    if (above.depth() > below.depth()) {
                        return "depth rises with height" + atBlock(blockX, quartY, blockZ);
                    }
                    below = above;
                }
            }
        }
        return null;
    }

    // Where a spot check failed, for the log.
    private static String atBlock(int blockX, int quartY, int blockZ) {
        return " at block (" + blockX + ", " + QuartPos.toBlock(quartY) + ", " + blockZ + ")";
    }

    // The highest quart (the 4-block steps biomes are sampled on) inside the world: the check's sample height,
    // and where the spot check stops.
    private static int topQuartY(ServerLevel level) {
        return QuartPos.fromBlock(level.getMaxBuildHeight() - 4);
    }
}
