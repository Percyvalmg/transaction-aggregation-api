package com.percyvalmasuku.txagg.ingestion.adapter.out.messaging;

import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import com.percyvalmasuku.txagg.ingestion.application.OutboxRelay;
import java.nio.charset.StandardCharsets;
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
import org.apache.kafka.clients.producer.ProducerRecord;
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
 * sends each row's {@code TransactionIngested} event keyed by customer id with the stored
 * {@code traceparent} as a header, waits for every acknowledgement, and marks the rows published.
 * Any failure rolls the transaction back and the rows stay pending; events already acknowledged
 * are sent again with the next batch (at-least-once).
 *
 * <p>Log lines carry no field of a transaction: only counts and failure types (NFR5).
 */
public class KafkaOutboxRelay implements OutboxRelay {

    static final String TRACEPARENT_HEADER = "traceparent";

    private static final Logger log = LoggerFactory.getLogger(KafkaOutboxRelay.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final KafkaOperations<String, TransactionIngested> kafka;
    private final Clock clock;
    private final int batchSize;
    private final Duration sendTimeout;

    /**
     * @param batchSize most rows one batch publishes
     * @param sendTimeout longest wait for the acknowledgements of one batch
     */
    public KafkaOutboxRelay(
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            KafkaOperations<String, TransactionIngested> kafka,
            Clock clock,
            int batchSize,
            Duration sendTimeout) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be positive");
        }
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.transaction = new TransactionTemplate(transactionManager);
        this.kafka = Objects.requireNonNull(kafka, "kafka");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.batchSize = batchSize;
        this.sendTimeout = Objects.requireNonNull(sendTimeout, "sendTimeout");
    }

    @Override
    public int publishBatch() {
        Integer published = transaction.execute(status -> {
            List<OutboxRow> batch = lockBatch();
            if (batch.isEmpty()) {
                return 0;
            }
            long deadline = System.nanoTime() + sendTimeout.toNanos();
            List<CompletableFuture<?>> acknowledgements = new ArrayList<>(batch.size());
            for (OutboxRow row : batch) {
                // A send can block up to max.block.ms for metadata: never start one past the deadline,
                // nor after an earlier send has already failed.
                if (System.nanoTime() - deadline >= 0) {
                    throw new OutboxPublishException("acknowledgements not received within " + sendTimeout, null);
                }
                if (acknowledgements.stream().anyMatch(CompletableFuture::isCompletedExceptionally)) {
                    throw new OutboxPublishException("a send was not acknowledged", null);
                }
                acknowledgements.add(kafka.send(producerRecord(row)));
            }
            awaitAll(acknowledgements, deadline);
            markPublished(batch);
            return batch.size();
        });
        int count = published == null ? 0 : published;
        if (count > 0) {
            log.atDebug().log("Outbox relay published {} events", count);
        }
        return count;
    }

    private List<OutboxRow> lockBatch() {
        return jdbc.sql("""
                        select o.id, o.event_id, o.occurred_at, o.traceparent as trace_context,
                               t.id as transaction_id, t.customer_id, t.source, t.source_txn_id,
                               t.amount, t.currency, t.direction, t.transacted_at, t.description,
                               t.mcc, t.masked_card_ref
                          from outbox o
                          join canonical_transaction t on t.id = o.transaction_id
                         where o.published_at is null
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

    private static ProducerRecord<String, TransactionIngested> producerRecord(OutboxRow row) {
        RecordHeaders headers = new RecordHeaders();
        if (row.traceparent() != null) {
            headers.add(TRACEPARENT_HEADER, row.traceparent().getBytes(StandardCharsets.US_ASCII));
        }
        return new ProducerRecord<>(
                Topics.TRANSACTION_INGESTED,
                null,
                IngestedEventMapper.key(row),
                IngestedEventMapper.toEvent(row),
                headers);
    }

    /** Waits until every send is acknowledged; throws, so the batch rolls back, on the first failure or at the deadline. */
    private void awaitAll(List<CompletableFuture<?>> acknowledgements, long deadline) {
        CompletableFuture<Void> all = CompletableFuture.allOf(acknowledgements.toArray(CompletableFuture[]::new));
        // Fail as soon as one send fails rather than waiting for the others.
        acknowledgements.forEach(ack -> ack.whenComplete((result, failure) -> {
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
            throw new OutboxPublishException("a send was not acknowledged", e.getCause());
        } catch (TimeoutException e) {
            throw new OutboxPublishException("acknowledgements not received within " + sendTimeout, e);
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
