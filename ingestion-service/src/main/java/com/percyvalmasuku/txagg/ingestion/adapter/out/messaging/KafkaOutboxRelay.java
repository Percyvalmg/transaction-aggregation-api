package com.percyvalmasuku.txagg.ingestion.adapter.out.messaging;

import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import com.percyvalmasuku.txagg.ingestion.application.OutboxRelay;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.InvalidRecordException;
import org.apache.kafka.common.errors.RecordBatchTooLargeException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The outbox relay (AD-4), the only class of the service that produces to Kafka. In one local
 * transaction it locks a batch of pending rows with {@code FOR UPDATE SKIP LOCKED} in id order,
 * sends each row's {@code TransactionIngested} event keyed by customer id, waits for every
 * acknowledgement, and marks the rows published.
 * Any failure rolls the transaction back and the rows stay pending; events already acknowledged
 * are sent again with the next batch (at-least-once).
 *
 * <p>A failure that belongs to one row, not to the broker or the registry, counts as an attempt of
 * that row: it cannot be built into an event, or the broker refuses the record itself (too large,
 * invalid). At {@code maxAttempts} the row is parked ({@code failed_at} set) and later batches skip
 * it, so it cannot stall the rows behind it. Outages count nothing.
 *
 * <p>Each send is a publish span (see {@link RelaySpans}), a child of the {@code traceparent}
 * stored on the row, and the record's {@code traceparent} header is that span's context: the
 * consumers continue the ingest trace through the relay. The template has no Kafka observation of
 * its own, which would replace that header with the batch's context.
 *
 * <p>Every row a batch publishes, and every row of a batch that fails, is reported to
 * {@link RelayOutcomes}.
 *
 * <p>Log lines carry no field of a transaction: only counts, failure types and event ids (NFR5).
 */
public class KafkaOutboxRelay implements OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(KafkaOutboxRelay.class);

    /** Counts one failed attempt of a pending row; parks it at {@code :maxAttempts}. */
    private static final String COUNT_ATTEMPT = """
            update outbox
               set attempts = attempts + 1,
                   failed_at = case when attempts + 1 >= :maxAttempts then :now end
             where id = :id and published_at is null and failed_at is null
            returning failed_at is not null
            """;

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final KafkaOperations<String, TransactionIngested> kafka;
    private final Clock clock;
    private final int batchSize;
    private final Duration sendTimeout;
    private final int maxAttempts;
    private final RelaySpans spans;
    private final RelayOutcomes outcomes;

    /**
     * @param settings the batch size, send timeout and attempts of the relay
     * @param tracer where each row's publish span is started
     * @param outcomes where the rows published and failed are counted
     */
    public KafkaOutboxRelay(
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            KafkaOperations<String, TransactionIngested> kafka,
            Clock clock,
            Settings settings,
            Tracer tracer,
            RelayOutcomes outcomes) {
        Objects.requireNonNull(settings, "settings");
        if (settings.batchSize() < 1) {
            throw new IllegalArgumentException("batchSize must be positive");
        }
        if (settings.maxAttempts() < 1) {
            throw new IllegalArgumentException("maxAttempts must be positive");
        }
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.transaction = new TransactionTemplate(transactionManager);
        this.kafka = Objects.requireNonNull(kafka, "kafka");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.batchSize = settings.batchSize();
        this.sendTimeout = Objects.requireNonNull(settings.sendTimeout(), "sendTimeout");
        this.maxAttempts = settings.maxAttempts();
        this.spans = new RelaySpans(tracer, Topics.TRANSACTION_INGESTED);
        this.outcomes = Objects.requireNonNull(outcomes, "outcomes");
    }

    /**
     * @param batchSize most rows one batch publishes
     * @param sendTimeout longest wait for the acknowledgements of one batch
     * @param maxAttempts row-specific failures after which a row is parked
     */
    public record Settings(int batchSize, Duration sendTimeout, int maxAttempts) {}

    @Override
    public int publishBatch() {
        AtomicInteger locked = new AtomicInteger();
        Integer published;
        try {
            published = transaction.execute(status -> {
                List<OutboxRow> batch = lockBatch();
                locked.set(batch.size());
                return publish(batch);
            });
        } catch (RuntimeException e) {
            outcomes.failed(locked.get());
            if (e instanceof RowFailedException failedRow) {
                // The batch has rolled back; the attempt is counted in a transaction of its own.
                countAttempt(failedRow.rowId);
            }
            throw e;
        }
        int count = Objects.requireNonNullElse(published, 0);
        outcomes.published(count);
        if (count > 0) {
            log.atDebug().log("Outbox relay published {} events", count);
        }
        return count;
    }

    private int publish(List<OutboxRow> batch) {
        if (batch.isEmpty()) {
            return 0;
        }
        long deadline = System.nanoTime() + sendTimeout.toNanos();
        List<Send> sends = new ArrayList<>(batch.size());
        for (OutboxRow row : batch) {
            // A send can block up to max.block.ms for metadata: never start one past the deadline,
            // nor after an earlier send has already failed.
            if (System.nanoTime() - deadline >= 0) {
                throw new OutboxPublishException("acknowledgements not received within " + sendTimeout, null);
            }
            throwIfAnySendFailed(sends);
            sends.add(send(row));
        }
        awaitAll(sends, deadline);
        markPublished(batch);
        return batch.size();
    }

    private record Send(OutboxRow row, CompletableFuture<?> acknowledgement) {}

    /**
     * Sends one row inside its publish span, which ends with the acknowledgement; a row that cannot
     * be built or whose record the broker refuses fails as that row's.
     */
    private Send send(OutboxRow row) {
        Span span = spans.start(row);
        try {
            CompletableFuture<?> acknowledgement = sendTraced(row, span);
            acknowledgement.whenComplete((result, failure) -> RelaySpans.end(span, failure));
            return new Send(row, acknowledgement);
        } catch (RuntimeException e) {
            RelaySpans.end(span, e);
            throw e;
        }
    }

    private CompletableFuture<?> sendTraced(OutboxRow row, Span span) {
        ProducerRecord<String, TransactionIngested> producerRecord;
        try {
            producerRecord = producerRecord(row, span);
        } catch (RuntimeException e) {
            throw new RowFailedException(row.id(), "an outbox row could not be built into an event", e);
        }
        try (var _ = span.makeCurrent()) {
            return kafka.send(producerRecord);
        } catch (RuntimeException e) {
            if (refusesTheRecord(e)) {
                throw new RowFailedException(row.id(), "the broker refused an outbox row's record", e);
            }
            throw e;
        }
    }

    /** Throws the failure of the first send already known to have failed, if any. */
    private static void throwIfAnySendFailed(List<Send> sends) {
        for (Send send : sends) {
            if (send.acknowledgement().isCompletedExceptionally()) {
                throw failure(send);
            }
        }
    }

    private List<OutboxRow> lockBatch() {
        return jdbc.sql("""
                        select o.id, o.event_id, o.occurred_at, o.traceparent as trace_context,
                               t.id as transaction_id, t.customer_id, t.source, t.source_txn_id,
                               t.amount, t.currency, t.direction, t.transacted_at, t.description,
                               t.mcc, t.masked_card_ref
                          from outbox o
                          join canonical_transaction t on t.id = o.transaction_id
                         where o.published_at is null and o.failed_at is null
                         order by o.id
                         limit :batchSize
                           for update of o skip locked
                        """)
                .param("batchSize", batchSize)
                .query((rs, rowNumber) -> row(rs))
                .list();
    }

    private static OutboxRow row(ResultSet rs) throws SQLException {
        return new OutboxRow(
                rs.getLong("id"),
                rs.getObject("event_id", UUID.class),
                instant(rs, "occurred_at"),
                rs.getString("trace_context"),
                rs.getObject("transaction_id", UUID.class),
                rs.getObject("customer_id", UUID.class),
                rs.getString("source"),
                rs.getString("source_txn_id"),
                rs.getBigDecimal("amount"),
                rs.getString("currency"),
                rs.getString("direction"),
                instant(rs, "transacted_at"),
                rs.getString("description"),
                rs.getString("mcc"),
                rs.getString("masked_card_ref"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }

    /** The row's record, whose {@code traceparent} header is the context of its publish span. */
    private static ProducerRecord<String, TransactionIngested> producerRecord(OutboxRow row, Span span) {
        RecordHeaders headers = new RecordHeaders();
        RelaySpans.inject(span, headers);
        return new ProducerRecord<>(
                Topics.TRANSACTION_INGESTED,
                null,
                IngestedEventMapper.key(row),
                IngestedEventMapper.toEvent(row),
                headers);
    }

    /** Waits until every send is acknowledged; throws, so the batch rolls back, on the first failure or at the deadline. */
    private void awaitAll(List<Send> sends, long deadline) {
        CompletableFuture<Void> all = CompletableFuture.allOf(
                sends.stream().map(Send::acknowledgement).toArray(CompletableFuture[]::new));
        // Fail as soon as one send fails rather than waiting for the others.
        sends.forEach(send -> send.acknowledgement().whenComplete((result, failure) -> {
            if (failure != null) {
                all.completeExceptionally(failure);
            }
        }));
        try {
            all.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OutboxPublishException("interrupted while waiting for acknowledgements", e);
        } catch (ExecutionException e) {
            // Report the failed send of a row when one is known, so a row-specific failure is counted.
            throwIfAnySendFailed(sends);
            throw new OutboxPublishException("a send was not acknowledged", e.getCause());
        } catch (TimeoutException e) {
            throw new OutboxPublishException("acknowledgements not received within " + sendTimeout, e);
        }
    }

    /** The exception for a failed send: row-specific when the broker refused that record itself. */
    private static OutboxPublishException failure(Send send) {
        Throwable cause = send.acknowledgement().exceptionNow();
        if (refusesTheRecord(cause)) {
            return new RowFailedException(send.row().id(), "the broker refused an outbox row's record", cause);
        }
        return new OutboxPublishException("a send was not acknowledged", cause);
    }

    /** Failures that come back for this record whatever the state of the broker. */
    private static boolean refusesTheRecord(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof RecordTooLargeException
                    || t instanceof RecordBatchTooLargeException
                    || t instanceof InvalidRecordException) {
                return true;
            }
        }
        return false;
    }

    /** Counts one failed attempt of a row and parks it at {@code maxAttempts}; never throws. */
    private void countAttempt(long rowId) {
        try {
            Boolean parked = transaction.execute(status -> jdbc.sql(COUNT_ATTEMPT)
                    .param("maxAttempts", maxAttempts)
                    .param("now", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                    .param("id", rowId)
                    .query(Boolean.class)
                    .optional()
                    .orElse(false));
            if (Boolean.TRUE.equals(parked)) {
                log.atError()
                        .addKeyValue("outboxId", rowId)
                        .log("Outbox row parked after {} failed attempts; it is no longer published", maxAttempts);
            }
        } catch (RuntimeException e) {
            // The next batch fails on the same row and counts again.
            log.atWarn()
                    .addKeyValue("outboxId", rowId)
                    .log("Could not count a failed outbox attempt ({})", e.getClass().getSimpleName());
        }
    }

    /** A batch failed because of one row; that row's attempt is counted once the batch rolled back. */
    static final class RowFailedException extends OutboxPublishException {

        private final long rowId;

        RowFailedException(long rowId, String message, Throwable cause) {
            super(message, cause);
            this.rowId = rowId;
        }
    }

    private void markPublished(List<OutboxRow> batch) {
        List<Long> ids = batch.stream().map(OutboxRow::id).toList();
        int marked = jdbc.sql("update outbox set published_at = :now where id in (:ids)")
                .param("now", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .param("ids", ids)
                .update();
        if (marked != ids.size()) {
            throw new IllegalStateException("marked " + marked + " of " + ids.size() + " outbox rows");
        }
    }
}
