package com.percyvalmasuku.txagg.query.domain;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * What one transition of a read-model transaction does to the daily rollups (AD-9): the amount each
 * key gains (positive) or loses (negative). It is the contribution of the row after minus that of
 * the row before, so a transition that leaves the key and the amount alone changes nothing, and a
 * key whose change nets to zero is left out.
 *
 * @param deltas the signed change per key, in key order, none zero
 */
public record RollupChange(SortedMap<RollupKey, BigDecimal> deltas) {

    public RollupChange {
        deltas = Collections.unmodifiableSortedMap(new TreeMap<>(deltas));
        if (deltas.values().stream().anyMatch(delta -> delta.signum() == 0)) {
            throw new IllegalArgumentException("a rollup change holds no zero delta");
        }
    }

    /** The change from {@code before} to {@code after}; either is empty when there is no row. */
    public static RollupChange between(Optional<ReadTransaction> before, Optional<ReadTransaction> after) {
        SortedMap<RollupKey, BigDecimal> deltas = new TreeMap<>();
        after.ifPresent(row -> deltas.merge(RollupKey.of(row), row.amount(), BigDecimal::add));
        before.ifPresent(row -> deltas.merge(RollupKey.of(row), row.amount().negate(), BigDecimal::add));
        deltas.values().removeIf(delta -> delta.signum() == 0);
        return new RollupChange(deltas);
    }

    /** True when no rollup changes. */
    public boolean isEmpty() {
        return deltas.isEmpty();
    }
}
