package com.percyvalmasuku.txagg.query.application;

import com.percyvalmasuku.txagg.query.domain.RollupChange;

/**
 * The daily rollups (AD-9). Only {@link ApplyTransition} calls {@link #add}, in the database
 * transaction that writes the read-model row; the architecture test enforces it.
 */
public interface DailyRollupStore {

    /**
     * Adds each delta of {@code change} to its rollup, in key order. A rollup that does not exist
     * starts at zero; one that falls to zero is removed.
     *
     * <p>A loss on a rollup that does not exist, or one that would take it below zero, means the
     * rollups no longer match the read model: it fails, and the caller's transaction with it.
     */
    void add(RollupChange change);
}
