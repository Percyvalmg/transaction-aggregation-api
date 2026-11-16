package com.percyvalmasuku.txagg.query.application;

import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.util.Objects;
import java.util.Optional;
import org.springframework.transaction.support.TransactionOperations;

/**
 * The only writer of the read model (AD-9). In one database transaction it locks the row, applies
 * the transition from the state before to the state after, and writes only when they differ.
 * Later epics extend this one place (rollups) rather than adding a second writer.
 */
public class ApplyTransition {

    /** What applying a transition did to the read model. */
    public enum Outcome { INSERTED, UPDATED, UNCHANGED }

    /** An insert can lose a race to a concurrent insert of the same id; it is then applied again. */
    private static final int ATTEMPTS = 2;

    private final ReadModelStore store;
    private final TransactionOperations transaction;

    public ApplyTransition(ReadModelStore store, TransactionOperations transaction) {
        this.store = Objects.requireNonNull(store, "store");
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
                return Outcome.UPDATED;
            }
            if (store.insert(row)) {
                return Outcome.INSERTED;
            }
            // Inserted meanwhile by another transaction, now committed: lock that row and start over.
        }
        throw new IllegalStateException("could not apply the transition of " + transition.transactionId()
                + " after " + ATTEMPTS + " attempts");
    }
}
