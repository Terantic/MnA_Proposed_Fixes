package com.terantic.mnapfixes.search;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;

// Judges one candidate chunk of a structure search, cheapest test first.  Two shortcuts that need no terrain:
// the placement's own rule (frequency, exclusion zones), which vanilla's worldgen applies before it builds a
// start but vanilla's locate never asks; and BiomePrecheck.  Whatever they don't reject goes to vanilla's own
// presence check, and whatever that can't settle needs the chunk itself.
public class CandidateCheck {

    // REJECTED_BY_*: no start here, and which test said so.  FOUND: vanilla's presence check found a start
    // (not in skip-known mode).  NEEDS_CHUNK: only the chunk can tell; vanilla's check couldn't decide, or in
    // skip-known mode the start has to be loaded to claim it.
    public enum Result { REJECTED_BY_PLACEMENT, REJECTED_BY_BIOME, REJECTED_BY_VANILLA, FOUND, NEEDS_CHUNK }

    private final ServerLevel level;
    private final Structure structure;
    private final StructurePlacement placement;
    // The level's seeded placement state, which isStructureChunk reads.
    private final ChunkGeneratorStructureState state;
    // Which regions hold saved chunks; the shortcuts only run where none do.
    private final RegionSnapshot snapshot;
    private final BiomePrecheck precheck;
    // Vanilla's skip-known flag, passed on to its presence check.
    private final boolean skipKnown;
    private StructureCheckResult lastPresence;

    public CandidateCheck(ServerLevel level, Structure structure, StructurePlacement placement,
            RegionSnapshot snapshot, BiomePrecheck precheck, boolean skipKnown) {
        this.level = level;
        this.structure = structure;
        this.placement = placement;
        this.state = level.getChunkSource().getGeneratorState();
        this.snapshot = snapshot;
        this.precheck = precheck;
        this.skipKnown = skipKnown;
    }

    // The verdict for one candidate.  Also keeps vanilla's presence answer for lastPresence().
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
