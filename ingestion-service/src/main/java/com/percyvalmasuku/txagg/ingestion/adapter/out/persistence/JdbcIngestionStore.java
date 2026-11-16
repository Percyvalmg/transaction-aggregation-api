package com.percyvalmasuku.txagg.ingestion.adapter.out.persistence;

import com.percyvalmasuku.txagg.ingestion.application.IngestionStore;
import com.percyvalmasuku.txagg.ingestion.application.LeaseLostException;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalTransaction;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The ingestion store on PostgreSQL, with {@link JdbcClient} (AD-2, AD-3). */
@Repository
public class JdbcIngestionStore implements IngestionStore {

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;

    public JdbcIngestionStore(JdbcClient jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public Optional<ClaimedCursor> claim(
            Source source, UUID customerId, UUID leaseHolder, Instant now, Instant lockedUntil) {
        jdbc.sql("""
                        insert into source_cursor (source, customer_id)
                        values (:source, :customerId)
                        on conflict do nothing
                        """)
                .param("source", source.name())
                .param("customerId", customerId)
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
                .param("leaseHolder", leaseHolder)
                .param("source", source.name())
                .param("customerId", customerId)
                .param("now", utc(now))
                .query((rs, row) -> new ClaimedCursor(Optional.ofNullable(rs.getString("cursor"))))
                .optional();
    }

    @Override
    public int storePage(
            Source source,
            UUID customerId,
            UUID leaseHolder,
            Optional<String> expectedCursor,
            String nextCursor,
            List<CanonicalTransaction> transactions,
            Instant ingestedAt,
            Instant lockedUntil) {
        Integer inserted = transaction.execute(status -> {
            int count = 0;
            for (CanonicalTransaction row : transactions) {
                count += insert(row, ingestedAt);
            }
            int advanced = jdbc.sql("""
                            update source_cursor
                               set cursor = :nextCursor, locked_until = :lockedUntil
                             where source = :source and customer_id = :customerId
                               and lease_holder = :leaseHolder
                               and cursor is not distinct from :expectedCursor
                            """)
                    .param("nextCursor", nextCursor)
                    .param("lockedUntil", utc(lockedUntil))
                    .param("source", source.name())
                    .param("customerId", customerId)
                    .param("leaseHolder", leaseHolder)
                    .param("expectedCursor", expectedCursor.orElse(null), Types.VARCHAR)
                    .update();
            if (advanced != 1) {
                // Thrown inside the transaction, so the rows above are rolled back with it.
                throw new LeaseLostException("cursor of " + source + " for customer " + customerId
                        + " is no longer held by this unit at the expected position");
            }
            return count;
        });
        return inserted == null ? 0 : inserted;
    }

    private int insert(CanonicalTransaction row, Instant ingestedAt) {
        return jdbc.sql("""
                        insert into canonical_transaction (
                            id, source, source_txn_id, customer_id, amount, currency, direction,
                            transacted_at, description, mcc, masked_card_ref, ingested_at)
                        values (
                            :id, :source, :sourceTxnId, :customerId, :amount, :currency, :direction,
                            :transactedAt, :description, :mcc, :maskedCardRef, :ingestedAt)
                        on conflict (source, source_txn_id) do nothing
                        """)
                .param("id", UUID.randomUUID())
                .param("source", row.source().name())
                .param("sourceTxnId", row.sourceTxnId())
                .param("customerId", row.customerId())
                .param("amount", row.amount())
                .param("currency", row.currency())
                .param("direction", row.direction().name())
                .param("transactedAt", utc(row.transactedAt()))
                .param("description", row.description())
                .param("mcc", row.mcc(), Types.CHAR)
                .param("maskedCardRef", row.maskedCardRef(), Types.VARCHAR)
                .param("ingestedAt", utc(ingestedAt))
                .update();
    }

    @Override
    public void release(Source source, UUID customerId, UUID leaseHolder) {
        jdbc.sql("""
                        update source_cursor
                           set locked_until = null, lease_holder = null
                         where source = :source and customer_id = :customerId
                           and lease_holder = :leaseHolder
                        """)
                .param("source", source.name())
                .param("customerId", customerId)
                .param("leaseHolder", leaseHolder)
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
