package com.percyvalmasuku.txagg.ingestion.adapter.out.persistence;

import com.percyvalmasuku.txagg.ingestion.application.IngestionStore;
import com.percyvalmasuku.txagg.ingestion.application.LeaseLostException;
import com.percyvalmasuku.txagg.ingestion.application.StoredPage;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalTransaction;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The ingestion store on PostgreSQL, with {@link JdbcClient} (AD-2, AD-3). Each newly inserted
 * transaction gets its outbox row in the same statement, so in the page's transaction (AD-4).
 *
 * <p>Each page is stored inside a {@value #STORE_OBSERVATION} observation tagged with its
 * {@code source} and {@code customerId} only (AD-14). Its span, a child of the unit's, is the one
 * each outbox row's {@code traceparent} names, so the relay's publish span follows it in the same
 * trace.
 */
@Repository
public class JdbcIngestionStore implements IngestionStore {

    public static final String STORE_OBSERVATION = "txagg.ingestion.store";

    private static final String SOURCE = "source";
    private static final String CUSTOMER_ID = "customerId";
    private static final String LEASE_HOLDER = "leaseHolder";

    /** Moves the cursor of a page, only for the unit holding it at the position it read from. */
    private static final String ADVANCE_CURSOR = """
            update source_cursor
               set cursor = :nextCursor, locked_until = :lockedUntil
             where source = :source and customer_id = :customerId
               and lease_holder = :leaseHolder
               and cursor is not distinct from :expectedCursor
            """;

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final Supplier<String> traceparent;
    private final ObservationRegistry observations;

    /** Outbox rows carry the {@code traceparent} of the page's store span. */
    @Autowired
    public JdbcIngestionStore(
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            ObjectProvider<ObservationRegistry> observations) {
        this(jdbc, transactionManager, Traceparent::current,
                observations.getIfAvailable(() -> ObservationRegistry.NOOP));
    }

    /** Outbox rows carry the {@code traceparent} of the span current when the page is stored. */
    public JdbcIngestionStore(JdbcClient jdbc, PlatformTransactionManager transactionManager) {
        this(jdbc, transactionManager, Traceparent::current, ObservationRegistry.NOOP);
    }

    /** @param traceparent the W3C trace context stored on each outbox row; may supply null */
    public JdbcIngestionStore(
            JdbcClient jdbc, PlatformTransactionManager transactionManager, Supplier<String> traceparent) {
        this(jdbc, transactionManager, traceparent, ObservationRegistry.NOOP);
    }

    /**
     * @param traceparent the W3C trace context stored on each outbox row, read inside the page's
     *     store observation; may supply null
     * @param observations where each page's store observation is made
     */
    public JdbcIngestionStore(
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            Supplier<String> traceparent,
            ObservationRegistry observations) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
        this.traceparent = traceparent;
        this.observations = observations;
    }

    @Override
    public Optional<ClaimedCursor> claim(
            Source source, UUID customerId, UUID leaseHolder, Instant now, Instant lockedUntil) {
        jdbc.sql("""
                        insert into source_cursor (source, customer_id)
                        values (:source, :customerId)
                        on conflict do nothing
                        """)
                .param(SOURCE, source.name())
                .param(CUSTOMER_ID, customerId)
                .update();
        // One conditional update: of two units racing, PostgreSQL lets exactly one match.
        return jdbc.sql("""
                        update source_cursor
                           set locked_until = :lockedUntil, lease_holder = :leaseHolder
                         where source = :source and customer_id = :customerId
                           and (locked_until is null or locked_until < :now)
                        returning cursor
                        """)
                .param("lockedUntil", utc(lockedUntil))
                .param(LEASE_HOLDER, leaseHolder)
                .param(SOURCE, source.name())
                .param(CUSTOMER_ID, customerId)
                .param("now", utc(now))
                .query((rs, row) -> new ClaimedCursor(Optional.ofNullable(rs.getString("cursor"))))
                .optional();
    }

    @Override
    public StoredPage storePage(
            Source source,
            UUID customerId,
            UUID leaseHolder,
            Optional<String> expectedCursor,
            String nextCursor,
            List<CanonicalTransaction> transactions,
            Instant ingestedAt,
            Instant lockedUntil) {
        return Observation.createNotStarted(STORE_OBSERVATION, observations)
                .contextualName("store page")
                .lowCardinalityKeyValue(SOURCE, source.name())
                .highCardinalityKeyValue(CUSTOMER_ID, customerId.toString())
                .observe(() -> {
                    // Read inside the observation: the rows name the store span.
                    String trace = traceparent.get();
                    return transaction.execute(status -> {
                        StoredPage stored = insertAll(transactions, ingestedAt, trace);
                        advanceCursor(source, customerId, leaseHolder, expectedCursor, nextCursor, lockedUntil);
                        return stored;
                    });
                });
    }

    /** Inserts the page's transactions and their outbox rows; counts the rows newly inserted. */
    private StoredPage insertAll(List<CanonicalTransaction> transactions, Instant ingestedAt, String trace) {
        int count = 0;
        long lastOutboxId = 0;
        for (CanonicalTransaction row : transactions) {
            Optional<Long> outboxId = insert(row, ingestedAt, trace);
            if (outboxId.isPresent()) {
                count++;
                lastOutboxId = Math.max(lastOutboxId, outboxId.get());
            }
        }
        return new StoredPage(count, lastOutboxId);
    }

    /** Moves the cursor; throws inside the transaction, so the page rolls back, when the lease is lost. */
    private void advanceCursor(
            Source source,
            UUID customerId,
            UUID leaseHolder,
            Optional<String> expectedCursor,
            String nextCursor,
            Instant lockedUntil) {
        int advanced = jdbc.sql(ADVANCE_CURSOR)
                .param("nextCursor", nextCursor)
                .param("lockedUntil", utc(lockedUntil))
                .param(SOURCE, source.name())
                .param(CUSTOMER_ID, customerId)
                .param(LEASE_HOLDER, leaseHolder)
                .param("expectedCursor", expectedCursor.orElse(null), Types.VARCHAR)
                .update();
        if (advanced != 1) {
            throw new LeaseLostException("cursor of " + source + " for customer " + customerId
                    + " is no longer held by this unit at the expected position");
        }
    }

    /**
     * Inserts the transaction unless stored, and its outbox row only when it was inserted: a
     * duplicate returns no id, so the second insert selects no row.
     *
     * @return the id of the outbox row when the transaction was inserted; empty when it was already
     *     stored
     */
    private Optional<Long> insert(CanonicalTransaction row, Instant ingestedAt, String trace) {
        return jdbc.sql("""
                        with inserted as (
                            insert into canonical_transaction (
                                id, source, source_txn_id, customer_id, amount, currency, direction,
                                transacted_at, description, mcc, masked_card_ref, ingested_at)
                            values (
                                :id, :source, :sourceTxnId, :customerId, :amount, :currency, :direction,
                                :transactedAt, :description, :mcc, :maskedCardRef, :ingestedAt)
                            on conflict (source, source_txn_id) do nothing
                            returning id
                        )
                        insert into outbox (event_id, transaction_id, occurred_at, traceparent)
                        select :eventId, inserted.id, :ingestedAt, :traceparent from inserted
                        returning id
                        """)
                .param("id", UUID.randomUUID())
                .param("eventId", UUID.randomUUID())
                .param("traceparent", trace, Types.VARCHAR)
                .param(SOURCE, row.source().name())
                .param("sourceTxnId", row.sourceTxnId())
                .param(CUSTOMER_ID, row.customerId())
                .param("amount", row.amount())
                .param("currency", row.currency())
                .param("direction", row.direction().name())
                .param("transactedAt", utc(row.transactedAt()))
                .param("description", row.description())
                .param("mcc", row.mcc(), Types.CHAR)
                .param("maskedCardRef", row.maskedCardRef(), Types.VARCHAR)
                .param("ingestedAt", utc(ingestedAt))
                .query(Long.class)
                .optional();
    }

    @Override
    public void release(Source source, UUID customerId, UUID leaseHolder) {
        jdbc.sql("""
                        update source_cursor
                           set locked_until = null, lease_holder = null
                         where source = :source and customer_id = :customerId
                           and lease_holder = :leaseHolder
                        """)
                .param(SOURCE, source.name())
                .param(CUSTOMER_ID, customerId)
                .param(LEASE_HOLDER, leaseHolder)
                .update();
    }

    @Override
    public List<UUID> registeredCustomers() {
        return jdbc.sql("select customer_id from customer_registry order by customer_id")
                .query(UUID.class)
                .list();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
