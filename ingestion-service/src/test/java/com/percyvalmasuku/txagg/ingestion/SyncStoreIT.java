package com.percyvalmasuku.txagg.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.ingestion.application.SyncStore;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import com.percyvalmasuku.txagg.ingestion.domain.SourceSyncStatus;
import com.percyvalmasuku.txagg.ingestion.domain.Sync;
import com.percyvalmasuku.txagg.ingestion.domain.SyncFailureReason;
import com.percyvalmasuku.txagg.ingestion.domain.SyncSource;
import com.percyvalmasuku.txagg.ingestion.domain.SyncStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.dao.DataIntegrityViolationException;

/** The sync store on PostgreSQL (Story 6.1), and the start-up step that fails interrupted syncs. */
class SyncStoreIT extends SharedDatabaseContext {

    private static final Instant REQUESTED = Instant.parse("2026-11-20T10:00:00.123456Z");
    private static final List<Source> ALL = List.of(Source.CARD, Source.EFT, Source.CASH_VOUCHER, Source.POS);

    @Autowired
    private SyncStore store;

    private final UUID customer = UUID.randomUUID();

    @BeforeEach
    void noSync() {
        jdbc.sql("truncate sync_source_status, sync_job").update();
    }

    private Sync created() {
        Sync sync = Sync.requested(UUID.randomUUID(), customer, REQUESTED, ALL);
        assertThat(store.create(sync, REQUESTED)).isTrue();
        return sync;
    }

    /** Inserts one outbox row with its transaction; returns the row's id. */
    private long outboxRow(boolean published, boolean parked) {
        UUID transaction = UUID.randomUUID();
        jdbc.sql("""
                        insert into canonical_transaction (id, source, source_txn_id, customer_id, amount, currency,
                            direction, transacted_at, description, ingested_at)
                        values (:id, 'CARD', :sourceTxnId, :customer, 1, 'ZAR', 'DEBIT', now(), 'Synthetic', now())
                        """)
                .param("id", transaction)
                .param("sourceTxnId", transaction.toString())
                .param("customer", customer)
                .update();
        return jdbc.sql("""
                        insert into outbox (event_id, transaction_id, occurred_at, published_at, failed_at)
                        values (gen_random_uuid(), :id, now(),
                            case when :published then now() end, case when :parked then now() end)
                        returning id
                        """)
                .param("id", transaction)
                .param("published", published)
                .param("parked", parked)
                .query(Long.class)
                .single();
    }

    @Test
    void aCreatedSyncIsFoundByItsCustomerOnlyWithEverySourceInProgress() {
        Sync sync = created();

        assertThat(store.find(sync.id(), customer)).contains(sync);
        assertThat(store.find(sync.id(), UUID.randomUUID())).isEmpty();
        assertThat(store.find(UUID.randomUUID(), customer)).isEmpty();
        assertThat(store.inProgress()).containsExactly(sync);
    }

    @Test
    void onlyARegisteredCustomerIsRegistered() {
        jdbc.sql("insert into customer_registry (customer_id) values (:id)").param("id", customer).update();
        try {
            assertThat(store.isRegistered(customer)).isTrue();
            assertThat(store.isRegistered(UUID.randomUUID())).isFalse();
        } finally {
            jdbc.sql("delete from customer_registry where customer_id = :id").param("id", customer).update();
        }
    }

    @Test
    void aSourceEndsOnceAndKeepsItsReasonAndOutboxId() {
        Sync sync = created();

        store.endSource(sync.id(), Source.EFT, SourceSyncStatus.FAILED, SyncFailureReason.TIMEOUT, 12);
        store.endSource(sync.id(), Source.EFT, SourceSyncStatus.DONE, null, 99);
        store.endSource(sync.id(), Source.CARD, SourceSyncStatus.DONE, null, 7);

        assertThat(store.find(sync.id(), customer).orElseThrow().sources()).containsExactly(
                new SyncSource(Source.CARD, SourceSyncStatus.DONE, null, 7),
                new SyncSource(Source.EFT, SourceSyncStatus.FAILED, SyncFailureReason.TIMEOUT, 12),
                SyncSource.inProgress(Source.CASH_VOUCHER),
                SyncSource.inProgress(Source.POS));
    }

    @Test
    void aDoneSourceAlsoWaitsForRowsOfItsCustomerAndSourceStoredBeforeTheSyncsOwnUnitRan() {
        long storedByAPoll = outboxRow(false, false);
        Sync sync = created();

        // The sync's unit found nothing new: a scheduled poll had stored the rows just before.
        store.endSource(sync.id(), Source.CARD, SourceSyncStatus.DONE, null, 0);
        store.endSource(sync.id(), Source.EFT, SourceSyncStatus.DONE, null, 0);
        store.endSource(sync.id(), Source.POS, SourceSyncStatus.FAILED, SyncFailureReason.TIMEOUT, 0);

        assertThat(store.find(sync.id(), customer).orElseThrow().sources()).containsExactly(
                new SyncSource(Source.CARD, SourceSyncStatus.DONE, null, storedByAPoll),
                new SyncSource(Source.EFT, SourceSyncStatus.DONE, null, 0),
                SyncSource.inProgress(Source.CASH_VOUCHER),
                new SyncSource(Source.POS, SourceSyncStatus.FAILED, SyncFailureReason.TIMEOUT, 0));
    }

    @Test
    void aReasonOnASourceThatDidNotFailIsRefusedByTheTable() {
        UUID syncId = created().id();

        assertThatThrownBy(() -> store.endSource(syncId, Source.CARD, SourceSyncStatus.DONE,
                SyncFailureReason.TIMEOUT, 0)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aSyncEndsOnceWithItsCompletionTime() {
        Sync sync = created();
        Instant completed = REQUESTED.plusSeconds(4);

        assertThat(store.end(sync.id(), SyncStatus.COMPLETE, completed)).isTrue();
        assertThat(store.end(sync.id(), SyncStatus.FAILED, completed.plusSeconds(1))).isFalse();

        Sync ended = store.find(sync.id(), customer).orElseThrow();
        assertThat(ended.status()).isEqualTo(SyncStatus.COMPLETE);
        assertThat(ended.completedAt()).isEqualTo(completed);
        assertThat(store.inProgress()).isEmpty();
    }

    @Test
    void theRelayHasPublishedPastAnIdWhenNoRowUpToItIsPendingAndParkedRowsDoNotWait() {
        long published = outboxRow(true, false);
        long parked = outboxRow(false, true);
        long pending = outboxRow(false, false);

        assertThat(store.publishedThrough(0)).isTrue();
        assertThat(store.publishedThrough(published)).isTrue();
        assertThat(store.publishedThrough(parked)).as("a parked row no longer waits").isTrue();
        assertThat(store.publishedThrough(pending)).isFalse();

        jdbc.sql("update outbox set published_at = now() where id = :id").param("id", pending).update();
        assertThat(store.publishedThrough(pending)).isTrue();
    }

    @Test
    void failingInProgressSyncsFailsTheirUnfinishedSourcesWithoutAReasonAndLeavesEndedOnesAlone() {
        Sync ended = created();
        store.end(ended.id(), SyncStatus.FAILED, REQUESTED.plusSeconds(1));
        Sync running = created();
        store.endSource(running.id(), Source.CARD, SourceSyncStatus.DONE, null, 3);
        Instant restart = REQUESTED.plusSeconds(60);

        assertThat(store.failInProgress(restart)).isOne();

        Sync failed = store.find(running.id(), customer).orElseThrow();
        assertThat(failed.status()).isEqualTo(SyncStatus.FAILED);
        assertThat(failed.completedAt()).isEqualTo(restart);
        assertThat(failed.sources()).containsExactly(
                new SyncSource(Source.CARD, SourceSyncStatus.DONE, null, 3),
                new SyncSource(Source.EFT, SourceSyncStatus.FAILED, null, 0),
                new SyncSource(Source.CASH_VOUCHER, SourceSyncStatus.FAILED, null, 0),
                new SyncSource(Source.POS, SourceSyncStatus.FAILED, null, 0));
        assertThat(store.find(ended.id(), customer).orElseThrow().completedAt()).isEqualTo(REQUESTED.plusSeconds(1));
    }

    @Test
    void aStartFailsTheSyncsAPreviousRunLeftInProgress() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        try (var _ = new SpringApplicationBuilder(IngestionServiceApplication.class)
                .web(WebApplicationType.NONE)
                .run(IngestionDatabase.arguments(database.properties()))) {
            // Migrates the database.
        }
        UUID syncId = UUID.randomUUID();
        // A sync in flight when the service was killed: one source ended, three still running.
        database.asAdmin("""
                insert into ingestion.sync_job (id, customer_id, status, requested_at)
                values ('%1$s', '%2$s', 'IN_PROGRESS', now());
                insert into ingestion.sync_source_status (sync_id, source, status, last_outbox_id)
                values ('%1$s', 'CARD', 'DONE', 0), ('%1$s', 'EFT', 'IN_PROGRESS', 0),
                       ('%1$s', 'CASH_VOUCHER', 'IN_PROGRESS', 0), ('%1$s', 'POS', 'IN_PROGRESS', 0)"""
                .formatted(syncId, UUID.randomUUID()));

        try (var _ = new SpringApplicationBuilder(IngestionServiceApplication.class)
                .web(WebApplicationType.NONE)
                .run(IngestionDatabase.arguments(database.properties()))) {
            assertThat(database.asAdmin("select status || ':' || (completed_at is not null)"
                            + " from ingestion.sync_job where id = '" + syncId + "'"))
                    .containsExactly("FAILED:true");
            assertThat(database.asAdmin("select source || ':' || status || ':' || coalesce(failure_reason, '-')"
                            + " from ingestion.sync_source_status where sync_id = '" + syncId + "' order by source"))
                    .containsExactly("CARD:DONE:-", "CASH_VOUCHER:FAILED:-", "EFT:FAILED:-", "POS:FAILED:-");
        }
    }
}
