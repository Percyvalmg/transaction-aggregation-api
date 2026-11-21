package com.percyvalmasuku.txagg.query.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.query.domain.CategorisationStatus;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import com.percyvalmasuku.txagg.query.domain.RollupChange;
import com.percyvalmasuku.txagg.query.domain.RollupKey;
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
    private final InMemoryRollups rollups = new InMemoryRollups();
    private final ApplyTransition applyTransition = new ApplyTransition(store, rollups, transactions);

    private static ReadTransaction pending(UUID id, String amount) {
        return ReadTransaction.pending(
                id, UUID.randomUUID(), ReadTransaction.Source.CARD, "C-" + id, new BigDecimal(amount), "ZAR",
                ReadTransaction.Direction.DEBIT, Instant.parse("2026-11-16T23:30:00Z"), "Synthetic purchase",
                "5411", "****1234", JOHANNESBURG);
    }

    /** A row already in the read model, with its amount in the rollups as {@link ApplyTransition} would have put it. */
    private void seed(ReadTransaction row) {
        ReadTransaction previous = store.rows.put(row.transactionId(), row);
        rollups.add(RollupChange.between(Optional.ofNullable(previous), Optional.of(row)));
        rollups.changes.clear();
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
                CategorisationStatus.CATEGORISED, 3, null);
        seed(stored);

        // A redelivery, even one carrying different values, leaves the row as it is.
        assertThat(applyTransition.apply(Transition.ingested(pending(id, "99.00"))))
                .isEqualTo(ApplyTransition.Outcome.UNCHANGED);

        assertThat(store.rows.get(id)).isSameAs(stored);
        assertThat(store.calls).containsExactly("lock");
    }

    @Test
    void transitionThatChangesTheRowUpdatesIt() {
        ReadTransaction stored = pending(UUID.randomUUID(), "12.34");
        seed(stored);
        ReadTransaction categorised = new ReadTransaction(
                stored.transactionId(), stored.customerId(), stored.source(), stored.sourceTxnId(), stored.amount(),
                stored.currency(), stored.direction(), stored.transactedAt(), stored.businessDate(),
                stored.description(), stored.mcc(), stored.maskedCardRef(), "GROCERIES",
                CategorisationStatus.CATEGORISED, 1, null);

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
        seed(stored);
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
                CategorisationStatus.CATEGORISED, 1, null);

        assertThatThrownBy(() -> Transition.ingested(categorised)).isInstanceOf(IllegalArgumentException.class);
    }

    // --- Categorised (AD-6, AD-7) ---------------------------------------------------------------

    private static ReadTransaction overridden(ReadTransaction pending, String code, Integer rulesetVersion) {
        return new ReadTransaction(
                pending.transactionId(), pending.customerId(), pending.source(), pending.sourceTxnId(),
                pending.amount(), pending.currency(), pending.direction(), pending.transactedAt(),
                pending.businessDate(), pending.description(), pending.mcc(), pending.maskedCardRef(), code,
                CategorisationStatus.OVERRIDDEN, rulesetVersion, Instant.parse("2026-11-20T10:00:00Z"));
    }

    @Test
    void categorisedEventGivesAPendingRowItsCategoryStatusAndRuleset() {
        ReadTransaction stored = pending(UUID.randomUUID(), "12.34");
        seed(stored);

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
        InMemoryRollups otherRollups = new InMemoryRollups();
        ApplyTransition reversed = new ApplyTransition(other, otherRollups, transactions);

        applyTransition.apply(Transition.ingested(ingested));
        applyTransition.apply(Transition.categorised(categorised));
        reversed.apply(Transition.categorised(categorised));
        reversed.apply(Transition.ingested(ingested));

        assertThat(store.rows).isEqualTo(other.rows).containsEntry(ingested.transactionId(), categorised);
        assertThat(rollups.totals).isEqualTo(otherRollups.totals).isEqualTo(Map.of(
                RollupKey.of(categorised), new BigDecimal("12.3400")));
    }

    @Test
    void aLowerRulesetVersionChangesNothingAndAnEqualOrHigherOneIsApplied() {
        ReadTransaction ingested = pending(UUID.randomUUID(), "12.34");
        UUID id = ingested.transactionId();
        seed(ingested.categorised("UTILITIES", 3));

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
            seed(stored);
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

    // --- Override (FR19, FR20, AD-7) -------------------------------------------------------------

    private static final Instant CHOSEN_AT = Instant.parse("2026-11-21T09:15:30.123456789Z");

    @Test
    void anOverrideGivesAPendingOrCategorisedRowTheCodeStatusAndTimeAndKeepsTheRulesetVersion() {
        ReadTransaction ingested = pending(UUID.randomUUID(), "12.34");
        for (ReadTransaction stored : List.of(ingested, ingested.categorised("UTILITIES", 2))) {
            seed(stored);

            assertThat(applyTransition.apply(Transition.overridden(
                            stored.transactionId(), stored.customerId(), "INSURANCE", CHOSEN_AT)))
                    .isEqualTo(ApplyTransition.Outcome.UPDATED);

            ReadTransaction row = store.rows.get(stored.transactionId());
            assertThat(row.status()).isEqualTo(CategorisationStatus.OVERRIDDEN);
            assertThat(row.categoryCode()).isEqualTo("INSURANCE");
            assertThat(row.rulesetVersion()).isEqualTo(stored.rulesetVersion());
            assertThat(row.overriddenAt()).as("to the microsecond")
                    .isEqualTo(Instant.parse("2026-11-21T09:15:30.123456Z"));
            assertThat(rollups.totals).isEqualTo(Map.of(RollupKey.of(row), new BigDecimal("12.3400")));
        }
    }

    @Test
    void anotherCodeReplacesTheOverrideAndTheSameCodeChangesNothing() {
        ReadTransaction ingested = pending(UUID.randomUUID(), "12.34");
        UUID id = ingested.transactionId();
        seed(ingested);
        applyTransition.apply(Transition.overridden(id, ingested.customerId(), "INSURANCE", CHOSEN_AT));
        ReadTransaction first = store.rows.get(id);
        store.calls.clear();
        rollups.changes.clear();

        assertThat(applyTransition.apply(Transition.overridden(
                        id, ingested.customerId(), "INSURANCE", CHOSEN_AT.plusSeconds(60))))
                .isEqualTo(ApplyTransition.Outcome.UNCHANGED);
        assertThat(store.rows.get(id)).isSameAs(first);
        assertThat(store.calls).containsExactly("lock");
        assertThat(rollups.changes).isEmpty();

        Instant later = CHOSEN_AT.plusSeconds(120);
        assertThat(applyTransition.apply(Transition.overridden(id, ingested.customerId(), "TRANSFERS", later)))
                .isEqualTo(ApplyTransition.Outcome.UPDATED);
        assertThat(store.rows.get(id).categoryCode()).isEqualTo("TRANSFERS");
        assertThat(store.rows.get(id).overriddenAt()).isEqualTo(later.truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        assertThat(rollups.totals).isEqualTo(Map.of(RollupKey.of(store.rows.get(id)), new BigDecimal("12.3400")));
    }

    @Test
    void choosingTheCategoryTheRulesGaveMakesItOverriddenWithoutMovingAnyAmount() {
        ReadTransaction stored = pending(UUID.randomUUID(), "12.34").categorised("UTILITIES", 1);
        seed(stored);

        assertThat(applyTransition.apply(Transition.overridden(
                        stored.transactionId(), stored.customerId(), "UTILITIES", CHOSEN_AT)))
                .isEqualTo(ApplyTransition.Outcome.UPDATED);

        assertThat(store.rows.get(stored.transactionId()).status()).isEqualTo(CategorisationStatus.OVERRIDDEN);
        assertThat(rollups.changes).isEmpty();
        assertThat(applyTransition.apply(Transition.categorised(stored.categorised("INSURANCE", 2))))
                .isEqualTo(ApplyTransition.Outcome.UNCHANGED);
    }

    @Test
    void anOverrideOfAnotherCustomersOrAnAbsentTransactionChangesNothing() {
        ReadTransaction theirs = pending(UUID.randomUUID(), "12.34");
        seed(theirs);
        rollups.changes.clear();

        assertThat(applyTransition.apply(Transition.overridden(
                        theirs.transactionId(), UUID.randomUUID(), "INSURANCE", CHOSEN_AT)))
                .isEqualTo(ApplyTransition.Outcome.UNCHANGED);
        assertThat(applyTransition.apply(Transition.overridden(
                        UUID.randomUUID(), theirs.customerId(), "INSURANCE", CHOSEN_AT)))
                .isEqualTo(ApplyTransition.Outcome.UNCHANGED);

        assertThat(store.rows).containsExactly(Map.entry(theirs.transactionId(), theirs));
        assertThat(store.calls).doesNotContain("insert", "update");
        assertThat(rollups.changes).isEmpty();
    }

    @Test
    void anOverrideAndACategorisedEventEndOverriddenInEitherOrder() {
        ReadTransaction ingested = pending(UUID.randomUUID(), "12.34");
        UUID id = ingested.transactionId();
        Transition override = Transition.overridden(id, ingested.customerId(), "INSURANCE", CHOSEN_AT);
        Transition categorised = Transition.categorised(ingested.categorised("UTILITIES", 5));
        InMemoryStore other = new InMemoryStore();
        InMemoryRollups otherRollups = new InMemoryRollups();
        ApplyTransition reversed = new ApplyTransition(other, otherRollups, transactions);
        reversed.apply(Transition.ingested(ingested));
        applyTransition.apply(Transition.ingested(ingested));

        applyTransition.apply(override);
        applyTransition.apply(categorised);
        reversed.apply(categorised);
        reversed.apply(override);

        // Only the rule-set version may differ: it is the one the row held when the customer chose.
        assertThat(store.rows.get(id).rulesetVersion()).isNull();
        assertThat(other.rows.get(id).rulesetVersion()).isEqualTo(5);
        for (ReadTransaction row : List.of(store.rows.get(id), other.rows.get(id))) {
            assertThat(row.status()).isEqualTo(CategorisationStatus.OVERRIDDEN);
            assertThat(row.categoryCode()).isEqualTo("INSURANCE");
            assertThat(row.overriddenAt()).isEqualTo(Instant.parse("2026-11-21T09:15:30.123456Z"));
        }
        assertThat(rollups.totals).isEqualTo(otherRollups.totals)
                .isEqualTo(Map.of(RollupKey.of(store.rows.get(id)), new BigDecimal("12.3400")));
    }

    // --- Rollups (AD-9) --------------------------------------------------------------------------

    @Test
    void anInsertedPendingTransactionAddsItsAmountUnderThePendingMarker() {
        ReadTransaction arrived = pending(UUID.randomUUID(), "12.34");

        applyTransition.apply(Transition.ingested(arrived));

        RollupKey key = RollupKey.of(arrived);
        assertThat(key.category()).isEqualTo(RollupKey.PENDING);
        assertThat(key.businessDate()).as("the stored business date").isEqualTo(arrived.businessDate());
        assertThat(rollups.totals).isEqualTo(Map.of(key, new BigDecimal("12.3400")));
        assertThat(rollups.changes).hasSize(1);
    }

    @Test
    void categorisingMovesTheAmountFromThePendingMarkerToTheCategoryAndRecategorisingMovesItOn() {
        ReadTransaction ingested = pending(UUID.randomUUID(), "12.34");
        applyTransition.apply(Transition.ingested(ingested));

        applyTransition.apply(Transition.categorised(ingested.categorised("UTILITIES", 1)));
        assertThat(rollups.totals).isEqualTo(Map.of(
                RollupKey.of(ingested.categorised("UTILITIES", 1)), new BigDecimal("12.3400")));

        applyTransition.apply(Transition.categorised(ingested.categorised("INSURANCE", 2)));
        assertThat(rollups.totals).isEqualTo(Map.of(
                RollupKey.of(ingested.categorised("INSURANCE", 2)), new BigDecimal("12.3400")));
        assertThat(rollups.changes).hasSize(3);
    }

    @Test
    void aNewRulesetVersionWithTheSameCategoryUpdatesTheRowButWritesNoRollup() {
        ReadTransaction ingested = pending(UUID.randomUUID(), "12.34");
        applyTransition.apply(Transition.categorised(ingested.categorised("UTILITIES", 1)));
        rollups.changes.clear();

        assertThat(applyTransition.apply(Transition.categorised(ingested.categorised("UTILITIES", 2))))
                .isEqualTo(ApplyTransition.Outcome.UPDATED);

        assertThat(rollups.changes).isEmpty();
    }

    @Test
    void anUnchangedTransitionOrALostInsertWritesNoRollup() {
        ReadTransaction ingested = pending(UUID.randomUUID(), "12.34");
        applyTransition.apply(Transition.categorised(ingested.categorised("UTILITIES", 3)));
        rollups.changes.clear();

        applyTransition.apply(Transition.ingested(ingested));
        applyTransition.apply(Transition.categorised(ingested.categorised("UTILITIES", 3)));
        applyTransition.apply(Transition.categorised(ingested.categorised("INSURANCE", 2)));
        assertThat(rollups.changes).as("redeliveries and a lower version").isEmpty();
        seed(overridden(ingested, "PROFESSIONAL_SERVICES", 3));
        applyTransition.apply(Transition.categorised(ingested.categorised("INSURANCE", 4)));
        ReadTransaction other = pending(UUID.randomUUID(), "1");
        store.concurrentInsert = other;
        applyTransition.apply(Transition.ingested(other));

        assertThat(rollups.changes).isEmpty();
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

    /** The rollups in memory: the running total per key, zeros removed, and each change received. */
    private static final class InMemoryRollups implements DailyRollupStore {

        final Map<RollupKey, BigDecimal> totals = new HashMap<>();
        final List<RollupChange> changes = new ArrayList<>();

        @Override
        public void add(RollupChange change) {
            changes.add(change);
            change.deltas().forEach((key, delta) -> {
                BigDecimal total = totals.getOrDefault(key, BigDecimal.ZERO).add(delta);
                if (total.signum() < 0) {
                    throw new IllegalStateException("negative rollup");
                }
                if (total.signum() == 0) {
                    totals.remove(key);
                } else {
                    totals.put(key, total);
                }
            });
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
