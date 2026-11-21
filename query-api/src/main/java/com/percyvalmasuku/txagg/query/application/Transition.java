package com.percyvalmasuku.txagg.query.application;

import com.percyvalmasuku.txagg.query.domain.CategorisationStatus;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One change of one read-model transaction, from its state before to its state after (AD-9). It
 * computes and never writes: {@link ApplyTransition} locks the row, applies the transition and
 * writes the result.
 */
public interface Transition {

    /** The transaction this transition changes. */
    UUID transactionId();

    /**
     * The state after, given the state before; equal to {@code before} when nothing changes.
     *
     * @param before the locked row, empty when the read model does not hold the transaction yet
     */
    Optional<ReadTransaction> apply(Optional<ReadTransaction> before);

    /**
     * A {@code TransactionIngested} event (AD-6): row absent, the transaction is inserted as
     * {@code PENDING}; row present, nothing changes, whatever the event says.
     *
     * @param arrived the transaction as the event carries it, {@code PENDING}
     */
    static Transition ingested(ReadTransaction arrived) {
        Objects.requireNonNull(arrived, "arrived");
        if (arrived.status() != CategorisationStatus.PENDING) {
            throw new IllegalArgumentException("an ingested transaction is PENDING");
        }
        return new Transition() {
            @Override
            public UUID transactionId() {
                return arrived.transactionId();
            }

            @Override
            public Optional<ReadTransaction> apply(Optional<ReadTransaction> before) {
                return before.isPresent() ? before : Optional.of(arrived);
            }
        };
    }

    /**
     * A {@code TransactionCategorised} event (AD-6): row absent, the transaction is inserted as the
     * event carries it, {@code CATEGORISED}; row {@code OVERRIDDEN}, nothing changes (AD-7); otherwise
     * the row takes the event's category, status and rule-set version when that version is not lower
     * than the stored one, and keeps everything else. A redelivery leaves the row equal, so nothing
     * is written.
     *
     * @param arrived the embedded transaction with the event's category, {@code CATEGORISED}
     */
    static Transition categorised(ReadTransaction arrived) {
        Objects.requireNonNull(arrived, "arrived");
        if (arrived.status() != CategorisationStatus.CATEGORISED) {
            throw new IllegalArgumentException("a categorised transaction is CATEGORISED");
        }
        return new Transition() {
            @Override
            public UUID transactionId() {
                return arrived.transactionId();
            }

            @Override
            public Optional<ReadTransaction> apply(Optional<ReadTransaction> before) {
                return Optional.of(before.map(this::applyTo).orElse(arrived));
            }

            private ReadTransaction applyTo(ReadTransaction stored) {
                boolean older = stored.rulesetVersion() != null
                        && arrived.rulesetVersion() < stored.rulesetVersion();
                if (stored.status() == CategorisationStatus.OVERRIDDEN || older) {
                    return stored;
                }
                return stored.categorised(arrived.categoryCode(), arrived.rulesetVersion());
            }
        };
    }

    /**
     * A customer's override of the category (FR19, FR20, AD-7): the row of {@code customerId} takes
     * {@code categoryCode}, status {@code OVERRIDDEN} and {@code at}, whatever it held before. A row
     * that is absent or another customer's is left as it is (AD-10), and so is one already
     * overridden to the same code: repeating an override changes nothing.
     *
     * @param at when the customer chose; kept to the microsecond, as the database stores it
     */
    static Transition overridden(UUID transactionId, UUID customerId, String categoryCode, Instant at) {
        Objects.requireNonNull(transactionId, "transactionId");
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(categoryCode, "categoryCode");
        Instant chosenAt = Objects.requireNonNull(at, "at").truncatedTo(ChronoUnit.MICROS);
        return new Transition() {
            @Override
            public UUID transactionId() {
                return transactionId;
            }

            @Override
            public Optional<ReadTransaction> apply(Optional<ReadTransaction> before) {
                return before.map(this::applyTo);
            }

            private ReadTransaction applyTo(ReadTransaction stored) {
                boolean unchanged = stored.status() == CategorisationStatus.OVERRIDDEN
                        && stored.categoryCode().equals(categoryCode);
                if (!stored.customerId().equals(customerId) || unchanged) {
                    return stored;
                }
                return stored.overridden(categoryCode, chosenAt);
            }
        };
    }
}
