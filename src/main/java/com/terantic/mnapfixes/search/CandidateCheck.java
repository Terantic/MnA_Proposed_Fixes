package com.terantic.mnapfixes.search;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;

public class CandidateCheck {

    public enum Result { REJECTED_BY_PLACEMENT, REJECTED_BY_BIOME, REJECTED_BY_VANILLA, FOUND, NEEDS_CHUNK }
    
    private final ServerLevel level;
    private final Structure structure;
    private final StructurePlacement placement;
    private final ChunkGeneratorStructureState state;
    private final RegionSnapshot snapshot;
    private final BiomePrecheck precheck;
    private final boolean skipKnown;
    private StructureCheckResult lastPresence;

    public CandidateCheck(ServerLevel level, Structure structure, StructurePlacement placement,
            RegionSnapshot snapshot, BiomePrecheck  precheck, boolean skipKnown) {
                this.level = level;
                this.structure = structure;
                this.placement = placement;
                this.state = level.getChunkSource().getGeneratorState();
                this.snapshot = snapshot;
                this.precheck = precheck;
                this.skipKnown = skipKnown;
            }
    
    public Result check(ChunkPos chunk) {
        // Both shortcuts describe what today's worldgen *would* build.  Saved data may come from
        // older worldgen, and vanilla reads it first, so regions with data go straight to vanilla.
        lastPresence = null;
        boolean savedData = snapshot.mayHaveSavedData(chunk);
        if (!savedData && !placement.isStructureChunk(state, chunk.x, chunk.z)) {
            return Result.REJECTED_BY_PLACEMENT;
        }
        if (!savedData && precheck.applies() && !snapshot.mayHaveSavedData(chunk) && precheck.rejects(chunk)) {
            return Result.REJECTED_BY_BIOME;
        }
        StructureCheckResult vanilla = level.structureManager().checkStructurePresence(chunk, structure, skipKnown);
        lastPresence = vanilla;
        if (vanilla == StructureCheckResult.START_NOT_PRESENT) {
            return Result.REJECTED_BY_VANILLA;
        }
        if (vanilla == StructureCheckResult.START_PRESENT && !skipKnown) {
            return Result.FOUND;
        }
        return Result.NEEDS_CHUNK;
    }

    // Vanilla's presence answer for the last candidate checked, or null if a shortcut rejected it first.
    public StructureCheckResult lastPresence() {
        return lastPresence;
    }
}
