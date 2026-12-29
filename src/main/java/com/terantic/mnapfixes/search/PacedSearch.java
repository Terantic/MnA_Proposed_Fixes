package com.terantic.mnapfixes.search;

// What the scheduler needs from a search.  BiomeSearchJob is the only one.
public interface PacedSearch {

    // FAILED: an exception ended the search.
    enum Status { RUNNING, FOUND, NOT_FOUND, FAILED }

    // Work until the budget is spent or the search ends; returns the status afterwards.
    PacedSearch.Status step(long budgetNanos);

    // RUNNING while the search goes on; afterwards, how it ended.
    PacedSearch.Status status();
}
