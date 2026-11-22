package com.terantic.mnapfixes.search;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

// What both the scheduler and compass need from a search, whatever it looks for:
// a structure (SearchJob) or a biome (BiomeSearchJob).
public interface PacedSearch {

    // Work until the budget is spent or the search ends; returns the status afterwards.
    SearchJob.Status step(long budgetNanos);

    // A search still RUNNING ends as a GAVE_UP; a finished one is left alone.
    void giveUp();

    SearchJob.Status status();

    // The found position; null unless FOUND
    BlockPos result();

    ServerLevel level();

    int steps();

    long workNanos();

    long longestStepNanos();

    // How far out the search has got: 0 at the start, 1 at the endge (for visuals).
    double progress();
}
