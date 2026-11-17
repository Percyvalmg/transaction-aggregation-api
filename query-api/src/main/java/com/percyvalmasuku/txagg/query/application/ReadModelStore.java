package com.percyvalmasuku.txagg.query.application;

import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.util.Optional;
import java.util.UUID;

/**
 * The read model's transactions (AD-9). Only {@link ApplyTransition} calls {@link #insert} and
 * {@link #update}; the architecture test enforces it. Every method runs inside the caller's
 * database transaction.
 */
public interface ReadModelStore {

    /** The row of {@code transactionId}, locked until the transaction ends; empty when there is none. */
    Optional<ReadTransaction> lock(UUID transactionId);

    /**
     * Inserts the row unless one with its id exists.
     *
     * @return true when inserted, false when a row with that id was already there
     */
    boolean insert(ReadTransaction row);

    /**
     * Replaces the existing row of the same id.
     *
     * @throws IllegalStateException when there is no such row
     */
    void update(ReadTransaction row);
}
