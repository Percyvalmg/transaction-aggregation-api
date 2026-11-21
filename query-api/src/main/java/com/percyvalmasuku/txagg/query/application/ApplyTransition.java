package com.percyvalmasuku.txagg.query.application;

import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import com.percyvalmasuku.txagg.query.domain.RollupChange;
import java.util.Objects;
import java.util.Optional;
import org.springframework.transaction.support.TransactionOperations;

/**
 * The only writer of the read model and of the daily rollups (AD-9). In one database transaction it
 * locks the row, applies the transition from the state before to the state after, and, only when
 * they differ, writes the row and the rollup change between them. Every transition (ingested,
 * categorised, and the customer's override) goes through here, so the rollups follow the read model.
 */
public class ApplyTransition {

    /** What applying a transition did to the read model. */
    public enum Outcome { INSERTED, UPDATED, UNCHANGED }

    /** An insert can lose a race to a concurrent insert of the same id; it is then applied again. */
    private static final int ATTEMPTS = 2;

    private final ReadModelStore store;
    private final DailyRollupStore rollups;
    private final TransactionOperations transaction;

    public ApplyTransition(ReadModelStore store, DailyRollupStore rollups, TransactionOperations transaction) {
        this.store = Objects.requireNonNull(store, "store");
        this.rollups = Objects.requireNonNull(rollups, "rollups");
        this.transaction = Objects.requireNonNull(transaction, "transaction");
    }

    /**
     * Applies {@code transition} to its row in one database transaction.
     *
     * @throws IllegalStateException when the transition removes a row or changes its id
     */
    public Outcome apply(Transition transition) {
        Objects.requireNonNull(transition, "transition");
        return transaction.execute(status -> applyLocked(transition));
    }

    private Outcome applyLocked(Transition transition) {
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            Optional<ReadTransaction> before = store.lock(transition.transactionId());
            Optional<ReadTransaction> after = transition.apply(before);
            if (after.equals(before)) {
                return Outcome.UNCHANGED;
            }
            ReadTransaction row = after.orElseThrow(() -> new IllegalStateException(
                    "a transition never removes a read-model transaction: " + transition.transactionId()));
            if (!row.transactionId().equals(transition.transactionId())) {
                throw new IllegalStateException("a transition never changes the transaction id: "
                        + transition.transactionId() + " became " + row.transactionId());
            }
            if (before.isPresent()) {
                store.update(row);
                addToRollups(before, after);
                return Outcome.UPDATED;
            }
            if (store.insert(row)) {
                addToRollups(before, after);
                return Outcome.INSERTED;
            }
            // Inserted meanwhile by another transaction, now committed: lock that row and start over.
        }
        throw new IllegalStateException("could not apply the transition of " + transition.transactionId()
                + " after " + ATTEMPTS + " attempts");
    }

    /** A row change that moves no amount (a new rule-set version, same category) writes no rollup. */
    private void addToRollups(Optional<ReadTransaction> before, Optional<ReadTransaction> after) {
        RollupChange change = RollupChange.between(before, after);
        if (!change.isEmpty()) {
            rollups.add(change);
        }
    }
}
