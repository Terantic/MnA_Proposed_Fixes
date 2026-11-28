package com.terantic.mnapfixes.search;

import java.util.ArrayList;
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
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;

// One paced structure search: vanilla's findNearestMapStructure,
// but it's cut into steps (the "engine" elsewhere in this addon, with BiomeSearchJob
// for biomes).  Walks candidate chunks ring by ring in vanilla's order (RingIterator),
// and reaches vanilla's verdict on each one: CandidateCheck first, then vanilla's own
// chunk-loading check when that can't decide.  Stops at the first hit, at the edge of
// maxRing, or when it gives up.  Used by the compass and the ritual (paced by
// SearchScheduler, at most a step per tick), and by any other MnA locate (a single
// step, under the unpaced cap).
public class SearchJob implements PacedSearch {

    // FAILED - An exception ended the search.  A ritual then leaves the locate to MnA; elsewhere it's a miss.
    // GAVE_UP - Step limit ran out.
    public enum Status { RUNNING, FOUND, NOT_FOUND, FAILED, GAVE_UP }

    // NORMAL: the nearest structure, generated or not (vanilla's skipKnown = false). SKIP_KNOWN: vanilla's
    // skip-known search, which claims each hit. NEW_ONLY: a normal-mode search that skips every
    // structure FootprintCheck finds not new.
    public enum Mode { NORMAL, SKIP_KNOWN, NEW_ONLY }

    private final ServerLevel level;
    private final Holder<Structure> structure;
    private final BlockPos origin;
    private ChunkPos resultChunk;
    private final int maxRing;
    private final Set<Holder<Structure>> structures;
    private final RandomSpreadStructurePlacement placement;
    private final Mode mode;
    private final boolean skipKnown;
    private final RingIterator rings;
    private final CandidateCheck check;

    private Status status = Status.RUNNING;
    private BlockPos result;
    private StructureCheckResult presence;
    private int candidates;
    private int confirmations;
    private long confirmNanos;
    private int steps;
    private int ring;
    private long workNanos;
    private long longestStepNanos;
    private final List<String> skips = new ArrayList<>();
    private int footprintChecks;
    private long footprintNanos;

    // The engine covers a structure with exactly one random-spread placement; anything else stays with vanilla.
    // Return that placement, or null.
    public static RandomSpreadStructurePlacement soleRandomSpread(ServerLevel level, Holder<Structure> structure) {
        List<StructurePlacement> placements = level.getChunkSource().getGeneratorState()
            .getPlacementsForStructure(structure);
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

    // The boolean form (the ritual and the bench): skipKnown picks SKIP_KNOWN, otherwise NORMAL.
    public SearchJob(ServerLevel level, Holder<Structure> structure, RandomSpreadStructurePlacement placement,
            BlockPos origin, int maxRing, boolean skipKnown) {
        this(level, structure, placement, origin, maxRing, skipKnown ? Mode.SKIP_KNOWN : Mode.NORMAL);
    }

    // And this one takes the mode itself: the closest structure (NORMAL), vanilla's skip-known (SKIP_KNOWN), or
    // the closest new one (NEW_ONLY).
    public SearchJob(ServerLevel level, Holder<Structure> structure, RandomSpreadStructurePlacement placement,
            BlockPos origin, int maxRing, Mode mode) {
        this.level = level;
        this.structure = structure;
        this.origin = origin.immutable();
        this.maxRing = maxRing;
        this.structures = Set.of(structure);
        this.placement = placement;
        this.mode = mode;
        this.skipKnown = mode == Mode.SKIP_KNOWN;
        long seed = level.getChunkSource().getGeneratorState().getLevelSeed();
        this.rings = new RingIterator(placement, seed, origin, maxRing);
        this.check = new CandidateCheck(level, structure.value(), placement, LevelCache.snapshot(level),
            new BiomePrecheck(level, structure.value()), this.skipKnown);
    }

    // Check candidates until the budget is spent or the search ends.  Always checks at least one, so every
    // call makes progress; a single expensive candidate can overrun the budget. An exception ends the search
    // as FAILED instead of escaping into the caller's ticks.
    public Status step(long budgetNanos) {
        long start = System.nanoTime();
        try {
            while (status == Status.RUNNING) {
                if (!rings.hasNext()) {
                    status = Status.NOT_FOUND;
                } else {
                    RingIterator.Candidate candidate = rings.next();
                    ring = candidate.ring();
                    checkCandidate(candidate.chunk());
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

    // Cheap checks first (CandidateCheck).  Only a NEEDS_CHUNK candidate goes on to vanilla's chunk-loading
    // check: a "confirmation", counted in confirmations and confirmNanos.
    private void checkCandidate(ChunkPos chunk) {
        candidates++;
        CandidateCheck.Result outcome = check.check(chunk);
        if (outcome == CandidateCheck.Result.FOUND) {
            accept(placement.getLocatePos(chunk), chunk);
        } else if (outcome == CandidateCheck.Result.NEEDS_CHUNK) {
            // Vanilla's own code from here: loads the chunk to STRUCTURE_STARTS,
            // and in skip-known mode claims the start.
            long start = System.nanoTime();
            Pair<BlockPos, Holder<Structure>> found = ChunkGeneratorAccessor.mnapfixes$getStructureGeneratingAt(
                structures, level, level.structureManager(), skipKnown, placement, chunk);
            confirmNanos += System.nanoTime() - start;
            confirmations++;
            if (found != null) {
                accept(found.getFirst(), chunk);
            }
        }
    }

    // A structure the search would return. In NEW_ONLY mode it must pass FootprintCheck first; if it
    // doesn't, it's recorded as a skip and the search goes on in ring order.
    private void accept(BlockPos pos, ChunkPos chunk) {
        if (mode == Mode.NEW_ONLY) {
            long start = System.nanoTime();
            FootprintCheck.Verdict verdict = FootprintCheck.test(level, structure, chunk);
            footprintNanos += System.nanoTime() - start;
            footprintChecks++;
            if (!verdict.isNew()) {
                skips.add(chunk + " (" + check.lastPresence() + "): " + verdict.why());
                return;
            }
        }
        finish(pos, chunk);
    }

    // We record the result and stop.
    private void finish(BlockPos pos, ChunkPos chunk) {
        result = pos;
        presence = check.lastPresence();
        resultChunk = chunk;
        status = Status.FOUND;
    }

    public void giveUp() {
        if (status == Status.RUNNING) {
            status = Status.GAVE_UP;
        }
    }

    // Upon a reload, we can continue where we left off: walk the rings past the 'checked' candidates without
    // checking them (they were all misses), and carry the saved step count over.  Call before the first step.
    public void resume(int checked, int savedSteps) {
        while (candidates < checked && rings.hasNext()) {
            ring = rings.next().ring();
            candidates++;
        }
        steps = savedSteps;
    }

    public ServerLevel level() {
        return level;
    }

    public BlockPos origin() {
        return origin;
    }

    public Holder<Structure> structure() {
        return structure;
    }

    public Status status() {
        return status;
    }

    public BlockPos result() {
        return result;
    }

    public ChunkPos resultChunk() {
        return resultChunk;
    }

    // Vanilla's presence answer behind a FOUND result: START_PRESENT (a start already saved or loaded) or
    // CHUNK_LOAD_NEEDED (none known, so confirmed by loading the chunk). Null until something is found.
    public StructureCheckResult presence() {
        return presence;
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

    public int ring() {
        return ring;
    }

    public int maxRing() {
        return maxRing;
    }

    public long workNanos() {
        return workNanos;
    }

    public long longestStepNanos() {
        return longestStepNanos;
    }

    public double progress() {
        return (double) ring / Math.max(1, maxRing);
    }

    public Mode mode() {
        return mode;
    }

    // NEW_ONLY: each structure skipped as not new, in ring order, with vanilla's presence answer and the reason.
    public List<String> skips() {
        return List.copyOf(skips);
    }

    public int footprintChecks() {
        return footprintChecks;
    }

    public long footprintNanos() {
        return footprintNanos;
    }
}
