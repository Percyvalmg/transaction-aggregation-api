package com.percyvalmasuku.txagg.query.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.query.domain.CategorisationStatus;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

class ApplyTransitionTest {

    private static final ZoneId JOHANNESBURG = ZoneId.of("Africa/Johannesburg");

    private final InMemoryStore store = new InMemoryStore();
    private final CountingTransactions transactions = new CountingTransactions();
    private final ApplyTransition applyTransition = new ApplyTransition(store, transactions);

    private static ReadTransaction pending(UUID id, String amount) {
        return ReadTransaction.pending(
                id, UUID.randomUUID(), ReadTransaction.Source.CARD, "C-" + id, new BigDecimal(amount), "ZAR",
                ReadTransaction.Direction.DEBIT, Instant.parse("2026-11-16T23:30:00Z"), "Synthetic purchase",
                "5411", "****1234", JOHANNESBURG);
    }

    @Test
    void ingestedTransactionAbsentFromTheReadModelIsInsertedPending() {
        ReadTransaction arrived = pending(UUID.randomUUID(), "12.34");

        assertThat(applyTransition.apply(Transition.ingested(arrived))).isEqualTo(ApplyTransition.Outcome.INSERTED);

        ReadTransaction row = store.rows.get(arrived.transactionId());
        assertThat(row).isEqualTo(arrived);
        assertThat(row.status()).isEqualTo(CategorisationStatus.PENDING);
        assertThat(row.categoryCode()).isNull();
        assertThat(row.rulesetVersion()).isNull();
        assertThat(store.calls).containsExactly("lock", "insert");
        assertThat(transactions.count).isEqualTo(1);
    }

    @Test
    void ingestedTransactionAlreadyPresentChangesNothingAndWritesNothing() {
        UUID id = UUID.randomUUID();
        ReadTransaction stored = new ReadTransaction(
                id, UUID.randomUUID(), ReadTransaction.Source.CARD, "C-1", new BigDecimal("12.34"), "ZAR",
                ReadTransaction.Direction.DEBIT, Instant.parse("2026-11-16T23:30:00Z"),
                java.time.LocalDate.parse("2026-11-17"), "Synthetic purchase", null, null, "GROCERIES",
                CategorisationStatus.CATEGORISED, 3);
        store.rows.put(id, stored);

        // A redelivery, even one carrying different values, leaves the row as it is.
        assertThat(applyTransition.apply(Transition.ingested(pending(id, "99.00"))))
                .isEqualTo(ApplyTransition.Outcome.UNCHANGED);

        assertThat(store.rows.get(id)).isSameAs(stored);
        assertThat(store.calls).containsExactly("lock");
    }

    @Test
    void transitionThatChangesTheRowUpdatesIt() {
        ReadTransaction stored = pending(UUID.randomUUID(), "12.34");
        store.rows.put(stored.transactionId(), stored);
        ReadTransaction categorised = new ReadTransaction(
                stored.transactionId(), stored.customerId(), stored.source(), stored.sourceTxnId(), stored.amount(),
                stored.currency(), stored.direction(), stored.transactedAt(), stored.businessDate(),
                stored.description(), stored.mcc(), stored.maskedCardRef(), "GROCERIES",
                CategorisationStatus.CATEGORISED, 1);

        assertThat(applyTransition.apply(transition(stored.transactionId(), before -> Optional.of(categorised))))
                .isEqualTo(ApplyTransition.Outcome.UPDATED);

        assertThat(store.rows).containsEntry(stored.transactionId(), categorised);
        assertThat(store.calls).containsExactly("lock", "update");
    }

    @Test
    void insertLostToAConcurrentInsertIsAppliedAgainOnTheRowThatWon() {
        ReadTransaction arrived = pending(UUID.randomUUID(), "12.34");
        ReadTransaction winner = pending(arrived.transactionId(), "12.34");
        store.concurrentInsert = winner;

        assertThat(applyTransition.apply(Transition.ingested(arrived))).isEqualTo(ApplyTransition.Outcome.UNCHANGED);

        assertThat(store.rows.get(arrived.transactionId())).isSameAs(winner);
        assertThat(store.calls).containsExactly("lock", "insert", "lock");
    }

    @Test
    void transitionMayNeitherRemoveARowNorChangeItsId() {
        ReadTransaction stored = pending(UUID.randomUUID(), "12.34");
        store.rows.put(stored.transactionId(), stored);
        UUID id = stored.transactionId();

        Transition removal = transition(id, before -> Optional.empty());
        assertThatThrownBy(() -> applyTransition.apply(removal))
                .isInstanceOf(IllegalStateException.class);
        Transition otherId = transition(id, before -> Optional.of(pending(UUID.randomUUID(), "1")));
        assertThatThrownBy(() -> applyTransition.apply(otherId)).isInstanceOf(IllegalStateException.class);
        assertThat(store.rows).containsOnlyKeys(id);
    }

    @Test
    void ingestedTransitionRequiresAPendingTransaction() {
        ReadTransaction pending = pending(UUID.randomUUID(), "1");
        ReadTransaction categorised = new ReadTransaction(
                pending.transactionId(), pending.customerId(), pending.source(), pending.sourceTxnId(),
                pending.amount(), pending.currency(), pending.direction(), pending.transactedAt(),
                pending.businessDate(), pending.description(), null, null, "GROCERIES",
                CategorisationStatus.CATEGORISED, 1);

        assertThatThrownBy(() -> Transition.ingested(categorised)).isInstanceOf(IllegalArgumentException.class);
    }

    // --- Categorised (AD-6, AD-7) ---------------------------------------------------------------

    private static ReadTransaction overridden(ReadTransaction pending, String code, Integer rulesetVersion) {
        return new ReadTransaction(
                pending.transactionId(), pending.customerId(), pending.source(), pending.sourceTxnId(),
                pending.amount(), pending.currency(), pending.direction(), pending.transactedAt(),
                pending.businessDate(), pending.description(), pending.mcc(), pending.maskedCardRef(), code,
                CategorisationStatus.OVERRIDDEN, rulesetVersion);
    }

    @Test
    void categorisedEventGivesAPendingRowItsCategoryStatusAndRuleset() {
        ReadTransaction stored = pending(UUID.randomUUID(), "12.34");
        store.rows.put(stored.transactionId(), stored);

        assertThat(applyTransition.apply(Transition.categorised(stored.categorised("UTILITIES", 1))))
                .isEqualTo(ApplyTransition.Outcome.UPDATED);

        ReadTransaction row = store.rows.get(stored.transactionId());
        assertThat(row.status()).isEqualTo(CategorisationStatus.CATEGORISED);
        assertThat(row.categoryCode()).isEqualTo("UTILITIES");
        assertThat(row.rulesetVersion()).isEqualTo(1);
        assertThat(row.amount()).isEqualTo(stored.amount());
        assertThat(store.calls).containsExactly("lock", "update");
    }

    @Test
    void categorisedEventOfAnAbsentTransactionInsertsItCategorisedAndALaterIngestedEventChangesNothing() {
        ReadTransaction ingested = pending(UUID.randomUUID(), "12.34");
        ReadTransaction categorised = ingested.categorised("UNCATEGORISED", 2);

        assertThat(applyTransition.apply(Transition.categorised(categorised)))
                .isEqualTo(ApplyTransition.Outcome.INSERTED);
        assertThat(applyTransition.apply(Transition.ingested(ingested))).isEqualTo(ApplyTransition.Outcome.UNCHANGED);

        assertThat(store.rows).containsEntry(ingested.transactionId(), categorised);
        assertThat(store.calls).containsExactly("lock", "insert", "lock");
    }

    @Test
    void theTwoEventsGiveTheSameRowInEitherOrder() {
        ReadTransaction ingested = pending(UUID.randomUUID(), "12.34");
        ReadTransaction categorised = ingested.categorised("RENT_AND_PREMISES", 3);
        InMemoryStore other = new InMemoryStore();
        ApplyTransition reversed = new ApplyTransition(other, transactions);

        applyTransition.apply(Transition.ingested(ingested));
        applyTransition.apply(Transition.categorised(categorised));
        reversed.apply(Transition.categorised(categorised));
        reversed.apply(Transition.ingested(ingested));

        assertThat(store.rows).isEqualTo(other.rows).containsEntry(ingested.transactionId(), categorised);
    }

    @Test
    void aLowerRulesetVersionChangesNothingAndAnEqualOrHigherOneIsApplied() {
        ReadTransaction ingested = pending(UUID.randomUUID(), "12.34");
        UUID id = ingested.transactionId();
        store.rows.put(id, ingested.categorised("UTILITIES", 3));

        assertThat(applyTransition.apply(Transition.categorised(ingested.categorised("INSURANCE", 2))))
                .isEqualTo(ApplyTransition.Outcome.UNCHANGED);
        assertThat(store.rows).containsEntry(id, ingested.categorised("UTILITIES", 3));

        assertThat(applyTransition.apply(Transition.categorised(ingested.categorised("INSURANCE", 3))))
                .isEqualTo(ApplyTransition.Outcome.UPDATED);
        assertThat(store.rows).containsEntry(id, ingested.categorised("INSURANCE", 3));

        assertThat(applyTransition.apply(Transition.categorised(ingested.categorised("UTILITIES", 4))))
                .isEqualTo(ApplyTransition.Outcome.UPDATED);
        assertThat(store.rows).containsEntry(id, ingested.categorised("UTILITIES", 4));
    }

    @Test
    void aRedeliveredCategorisedEventWritesNothing() {
        ReadTransaction categorised = pending(UUID.randomUUID(), "12.34").categorised("UTILITIES", 1);
        applyTransition.apply(Transition.categorised(categorised));
        store.calls.clear();

        assertThat(applyTransition.apply(Transition.categorised(categorised)))
                .isEqualTo(ApplyTransition.Outcome.UNCHANGED);

        assertThat(store.calls).containsExactly("lock");
    }

    @Test
    void anOverriddenRowIsNeverChangedByACategorisedEventWhateverItsRulesetVersion() {
        ReadTransaction ingested = pending(UUID.randomUUID(), "12.34");
        // Overridden after categorisation under version 2, and while still pending (no version).
        for (Integer storedVersion : new Integer[] {2, null}) {
            ReadTransaction stored = overridden(ingested, "PROFESSIONAL_SERVICES", storedVersion);
            store.rows.put(ingested.transactionId(), stored);
            for (int version : new int[] {1, 2, 3}) {
                assertThat(applyTransition.apply(Transition.categorised(ingested.categorised("UTILITIES", version))))
                        .isEqualTo(ApplyTransition.Outcome.UNCHANGED);
                assertThat(store.rows.get(ingested.transactionId())).isSameAs(stored);
            }
        }
    }

    @Test
    void categorisedTransitionRequiresACategorisedTransaction() {
        ReadTransaction pending = pending(UUID.randomUUID(), "1");

        assertThatThrownBy(() -> Transition.categorised(pending)).isInstanceOf(IllegalArgumentException.class);
        ReadTransaction overridden = overridden(pending, "UTILITIES", 1);
        assertThatThrownBy(() -> Transition.categorised(overridden)).isInstanceOf(IllegalArgumentException.class);
    }

    private static Transition transition(
            UUID id, java.util.function.Function<Optional<ReadTransaction>, Optional<ReadTransaction>> change) {
        return new Transition() {
            @Override
            public UUID transactionId() {
                return id;
            }

            @Override
            public Optional<ReadTransaction> apply(Optional<ReadTransaction> before) {
                return change.apply(before);
            }
        };
    }

    /** The read model in memory; records each call so a test can tell what was written. */
    private static final class InMemoryStore implements ReadModelStore {

        final Map<UUID, ReadTransaction> rows = new HashMap<>();
        final List<String> calls = new ArrayList<>();
        ReadTransaction concurrentInsert;

        @Override
        public Optional<ReadTransaction> lock(UUID transactionId) {
            calls.add("lock");
            return Optional.ofNullable(rows.get(transactionId));
        }

        @Override
        public boolean insert(ReadTransaction row) {
            calls.add("insert");
            if (concurrentInsert != null) {
                rows.put(concurrentInsert.transactionId(), concurrentInsert);
                concurrentInsert = null;
            }
            return rows.putIfAbsent(row.transactionId(), row) == null;
        }

        @Override
        public void update(ReadTransaction row) {
            calls.add("update");
            if (rows.replace(row.transactionId(), row) == null) {
                throw new IllegalStateException("no row");
            }
        }
    }

    private static final class CountingTransactions implements TransactionOperations {

        int count;

        @Override
        public <T> T execute(TransactionCallback<T> action) {
            count++;
            return TransactionOperations.withoutTransaction().execute(action);
        }
    }
}
