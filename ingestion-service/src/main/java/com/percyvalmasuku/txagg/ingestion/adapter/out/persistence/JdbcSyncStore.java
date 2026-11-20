package com.percyvalmasuku.txagg.ingestion.adapter.out.persistence;

import com.percyvalmasuku.txagg.ingestion.application.SyncStore;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import com.percyvalmasuku.txagg.ingestion.domain.SourceSyncStatus;
import com.percyvalmasuku.txagg.ingestion.domain.Sync;
import com.percyvalmasuku.txagg.ingestion.domain.SyncFailureReason;
import com.percyvalmasuku.txagg.ingestion.domain.SyncSource;
import com.percyvalmasuku.txagg.ingestion.domain.SyncStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The sync store on PostgreSQL, with {@link JdbcClient} (AD-2, AD-11). */
@Repository
public class JdbcSyncStore implements SyncStore {

    /** A sync with one row per source. */
    private static final String SELECT_SYNCS = """
            select j.id, j.customer_id, j.status, j.requested_at, j.completed_at,
                   s.source, s.status as source_status, s.failure_reason, s.last_outbox_id
              from sync_job j
              join sync_source_status s on s.sync_id = j.id
            """;

    private static final String SYNC_ID = "syncId";
    private static final String SOURCE = "source";
    private static final String STATUS = "status";
    private static final String CUSTOMER_ID = "customerId";
    private static final String COMPLETED_AT = "completedAt";

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;

    public JdbcSyncStore(JdbcClient jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public boolean isRegistered(UUID customerId) {
        return Boolean.TRUE.equals(jdbc.sql(
                        "select exists (select 1 from customer_registry where customer_id = :customerId)")
                .param(CUSTOMER_ID, customerId)
                .query(Boolean.class)
                .single());
    }

    @Override
    public void create(Sync sync) {
        transaction.executeWithoutResult(status -> {
            jdbc.sql("""
                            insert into sync_job (id, customer_id, status, requested_at, completed_at)
                            values (:id, :customerId, :status, :requestedAt, :completedAt)
                            """)
                    .param("id", sync.id())
                    .param(CUSTOMER_ID, sync.customerId())
                    .param(STATUS, sync.status().name())
                    .param("requestedAt", utc(sync.requestedAt()))
                    .param(COMPLETED_AT, sync.completedAt() == null ? null : utc(sync.completedAt()),
                            Types.TIMESTAMP_WITH_TIMEZONE)
                    .update();
            for (SyncSource source : sync.sources()) {
                jdbc.sql("""
                                insert into sync_source_status (sync_id, source, status, failure_reason, last_outbox_id)
                                values (:syncId, :source, :status, :failureReason, :lastOutboxId)
                                """)
                        .param(SYNC_ID, sync.id())
                        .param(SOURCE, source.source().name())
                        .param(STATUS, source.status().name())
                        .param("failureReason", source.failureReason() == null ? null : source.failureReason().name(),
                                Types.VARCHAR)
                        .param("lastOutboxId", source.lastOutboxId())
                        .update();
            }
        });
    }

    @Override
    public Optional<Sync> find(UUID syncId, UUID customerId) {
        List<Sync> syncs = read(jdbc.sql(SELECT_SYNCS + """
                         where j.id = :syncId and j.customer_id = :customerId
                         order by j.id
                        """)
                .param(SYNC_ID, syncId)
                .param(CUSTOMER_ID, customerId));
        return syncs.stream().findFirst();
    }

    @Override
    public void endSource(
            UUID syncId, Source source, SourceSyncStatus status, SyncFailureReason failureReason, long lastOutboxId) {
        // A DONE source also waits for rows of this customer and source another unit stored before
        // the sync's unit ran (a scheduled poll that held the cursor): the sync read past them too.
        jdbc.sql("""
                        update sync_source_status s
                           set status = :status, failure_reason = :failureReason,
                               last_outbox_id = case when :status = 'DONE' then greatest(:lastOutboxId, coalesce(
                                   (select max(o.id) from outbox o
                                      join canonical_transaction t on t.id = o.transaction_id
                                      join sync_job j on j.id = s.sync_id
                                     where t.customer_id = j.customer_id and t.source = s.source), 0))
                                   else :lastOutboxId end
                         where s.sync_id = :syncId and s.source = :source and s.status = 'IN_PROGRESS'
                        """)
                .param(STATUS, status.name())
                .param("failureReason", failureReason == null ? null : failureReason.name(), Types.VARCHAR)
                .param("lastOutboxId", lastOutboxId)
                .param(SYNC_ID, syncId)
                .param(SOURCE, source.name())
                .update();
    }

    @Override
    public List<Sync> inProgress() {
        return read(jdbc.sql(SELECT_SYNCS + """
                         where j.status = 'IN_PROGRESS'
                         order by j.requested_at, j.id
                        """));
    }

    @Override
    public boolean publishedThrough(long outboxId) {
        // The relay's own pending index serves this: rows not published and not parked.
        return !Boolean.TRUE.equals(jdbc.sql("""
                        select exists (
                            select 1 from outbox
                             where id <= :outboxId and published_at is null and failed_at is null)
                        """)
                .param("outboxId", outboxId)
                .query(Boolean.class)
                .single());
    }

    @Override
    public boolean end(UUID syncId, SyncStatus status, Instant completedAt) {
        return jdbc.sql("""
                        update sync_job set status = :status, completed_at = :completedAt
                         where id = :syncId and status = 'IN_PROGRESS'
                        """)
                .param(STATUS, status.name())
                .param(COMPLETED_AT, utc(completedAt))
                .param(SYNC_ID, syncId)
                .update() == 1;
    }

    @Override
    public int failInProgress(Instant completedAt) {
        return transaction.execute(status -> {
            jdbc.sql("""
                            update sync_source_status s set status = 'FAILED', failure_reason = null
                              from sync_job j
                             where j.id = s.sync_id and j.status = 'IN_PROGRESS' and s.status = 'IN_PROGRESS'
                            """)
                    .update();
            return jdbc.sql("""
                            update sync_job set status = 'FAILED', completed_at = :completedAt
                             where status = 'IN_PROGRESS'
                            """)
                    .param(COMPLETED_AT, utc(completedAt))
                    .update();
        });
    }

    /** Groups the rows of {@link #SELECT_SYNCS} into syncs, in the order they come. */
    private static List<Sync> read(JdbcClient.StatementSpec statement) {
        Map<UUID, SyncRow> rows = new LinkedHashMap<>();
        statement.query((ResultSet rs) -> {
            UUID id = rs.getObject("id", UUID.class);
            SyncRow row = rows.get(id);
            if (row == null) {
                row = new SyncRow(rs);
                rows.put(id, row);
            }
            row.sources.add(source(rs));
        });
        return rows.values().stream().map(SyncRow::toSync).toList();
    }

    private static SyncSource source(ResultSet rs) throws SQLException {
        String reason = rs.getString("failure_reason");
        return new SyncSource(
                Source.valueOf(rs.getString(SOURCE)),
                SourceSyncStatus.valueOf(rs.getString("source_status")),
                reason == null ? null : SyncFailureReason.valueOf(reason),
                rs.getLong("last_outbox_id"));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    /** The job columns of a sync while its source rows are read. */
    private static final class SyncRow {

        private final UUID id;
        private final UUID customerId;
        private final SyncStatus status;
        private final Instant requestedAt;
        private final Instant completedAt;
        private final List<SyncSource> sources = new ArrayList<>();

        SyncRow(ResultSet rs) throws SQLException {
            id = rs.getObject("id", UUID.class);
            customerId = rs.getObject("customer_id", UUID.class);
            status = SyncStatus.valueOf(rs.getString(STATUS));
            requestedAt = rs.getObject("requested_at", OffsetDateTime.class).toInstant();
            OffsetDateTime completed = rs.getObject("completed_at", OffsetDateTime.class);
            completedAt = completed == null ? null : completed.toInstant();
        }

        /** The sync, its sources in the order of {@link Source}. */
        Sync toSync() {
            sources.sort(Comparator.comparing(SyncSource::source));
            return new Sync(id, customerId, status, requestedAt, completedAt, sources);
        }
    }
}
