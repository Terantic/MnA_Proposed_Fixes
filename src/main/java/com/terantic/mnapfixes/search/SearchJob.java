package com.terantic.mnapfixes.search;

import java.util.List;
import java.util.Set;

import com.mojang.datafixers.util.Pair;

import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.mixin.ChunkGeneratorAccessor;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;

public class SearchJob {

    // Hard coded: longest possible search a single thread may hold.  Temp value
    public static final long SYNC_CAP_NANOS = 5_000_000_000L;
    public static final long TICK_BUDGET_NANOS = 10_000_000L;

    public enum Status {RUNNING, FOUND, NOT_FOUND, FAILED }

    private final ServerLevel level;
    private final Set<Holder<Structure>> structures;
    private final RandomSpreadStructurePlacement placement;
    private final boolean skipKnown;
    private final RingIterator rings;
    private final CandidateCheck check;

    private Status status = Status.RUNNING;
    private BlockPos result;
    private int candidates;
    private int confirmations;
    private long confirmNanos;
    private int steps;
    private long workNanos;
    private long longestStepNanos;

    // The engine covers a structure with exactly one random-spread placement; anything else stays with vanilla.
    // Return that placement, or null.
    public static RandomSpreadStructurePlacement soleRandomSpread(ServerLevel level, Holder<Structure> structure) {
        List<StructurePlacement> placements = level.getChunkSource().getGeneratorState().getPlacementsForStructure(structure);
        if (placements.size() == 1 && placements.get(0) instanceof RandomSpreadStructurePlacement spread) {
            return spread;
        }
        return null;
    }

    // Why the engine can't take this search.  Or null if it can--refused searches go to vanilla unchanged.
    public static String refusal(ServerLevel level, HolderSet<Structure> structures) {
        if (!level.getServer().isSameThread()) {
            return "not on the server thread...";
        }
        if (structures.size() != 1) {
            return structures.size() + " structures in one search.";
        }
        if (soleRandomSpread(level, structures.get(0)) == null) {
            return "not a single random-spread placement...";
        }
        return null;
    }

    public SearchJob(ServerLevel level, Holder<Structure> structure, RandomSpreadStructurePlacement placement,
            BlockPos origin, int maxRing, boolean skipKnown) {
        this.level = level;
        this.structures = Set.of(structure);
        this.placement = placement;
        this.skipKnown = skipKnown;
        long seed = level.getChunkSource().getGeneratorState().getLevelSeed();
        this.rings = new RingIterator(placement, seed, origin, maxRing);
        this.check = new CandidateCheck(level, structure.value(), placement, LevelCache.snapshot(level),
                new BiomePrecheck(level, structure.value()), skipKnown);
    }
    
    // Check candidates until the budget is spent or the search ends.  Always checks at least one, so every
    // call makes progress; a single expensivecandidate can overrun the budget. An exception ends the search
    // as FAILED instead of escaping into the caller's ticks.
    public Status step(long budgetNanos) {
        long start = System.nanoTime();
        try {
            while (status == Status.RUNNING) {
                if (!rings.hasNext()) {
                    status = Status.NOT_FOUND;
                } else {
                    checkCandidate(rings.next().chunk());
                    if (System.nanoTime() - start >= budgetNanos) {
                        break;
                    }
                }
            }
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("SearchJob: search failed after {} candidates", candidates, e);
            status = Status.FAILED;
        }
        long elapsed = System.nanoTime() - start;
        steps++;
        workNanos += elapsed;
        longestStepNanos = Math.max(longestStepNanos, elapsed);
        return status;
    }

    private void checkCandidate(ChunkPos chunk) {
        candidates++;
        CandidateCheck.Result outcome = check.check(chunk);
        if (outcome == CandidateCheck.Result.FOUND) {
            finish(placement.getLocatePos(chunk));
        } else if (outcome == CandidateCheck.Result.NEEDS_CHUNK) {
            // Vanilla's own code from here: loads the chunk to STRUCTURE_STARTS, and in skip known mode claims the start.
            long start = System.nanoTime();
            Pair<BlockPos, Holder<Structure>> found = ChunkGeneratorAccessor.mnapfixes$getStructureGeneratingAt(
                structures, level, level.structureManager(), skipKnown, placement, chunk);
            confirmNanos += System.nanoTime() - start;
            confirmations++;
            if (found != null) {
                finish(found.getFirst());
            }
        }
    }

    private void finish(BlockPos pos) {
        result = pos;
        status = Status.FOUND;
    }

    public Status status() {
        return status;
    }

    public BlockPos result() {
        return result;
    }

    public int candidates() {
        return candidates;
    }

    public int confirmations() {
        return confirmations;
    }

    public long confirmNanos() {
        return confirmNanos;
    }

    public int steps() {
        return steps;
    }

    public long workNanos() {
        return workNanos;
    }

    public long longestStepNanos() {
        return longestStepNanos;
    }
    
}
