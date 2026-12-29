package com.terantic.mnapfixes.search;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

// What the scheduler and the compass need from a search.  BiomeSearchJob is the only one.
public interface PacedSearch {

    // FAILED: an exception ended the search.  GAVE_UP: the step limit ran out.
    enum Status { RUNNING, FOUND, NOT_FOUND, FAILED, GAVE_UP }

    // Work until the budget is spent or the search ends; returns the status afterwards.
    PacedSearch.Status step(long budgetNanos);

    // A search still RUNNING ends as GAVE_UP; a finished one is left alone.
    void giveUp();

    // RUNNING while the search goes on; afterwards, how it ended.
    PacedSearch.Status status();

    // The found position; null unless FOUND.
    BlockPos result();

    ServerLevel level();

    // How many times step has run.
    int steps();

    // Time spent in step so far, in total.
    long workNanos();

    // The longest single step so far.
    long longestStepNanos();

    // How far out the search has got: 0 at the start, 1 at the edge (for visuals).
    double progress();
}
