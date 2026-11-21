package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import com.percyvalmasuku.txagg.query.application.ReadModelStore;
import com.percyvalmasuku.txagg.query.domain.CategorisationStatus;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The read model on PostgreSQL, with {@link JdbcClient} (AD-2). Runs in the caller's transaction. */
@Repository
public class JdbcReadModelStore implements ReadModelStore {

    static final String COLUMNS = """
            transaction_id, customer_id, source, source_txn_id, amount, currency, direction, transacted_at,
            business_date, description, mcc, masked_card_ref, category_code, categorisation_status,
            ruleset_version, overridden_at""";

    private final JdbcClient jdbc;

    public JdbcReadModelStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<ReadTransaction> lock(UUID transactionId) {
        return jdbc.sql("select " + COLUMNS + " from read_transaction where transaction_id = :id for update")
                .param("id", transactionId)
                .query((rs, row) -> row(rs))
                .optional();
    }

    @Override
    public boolean insert(ReadTransaction row) {
        return bind(jdbc.sql("insert into read_transaction (" + COLUMNS + """
                        )
                        values (
                            :transactionId, :customerId, :source, :sourceTxnId, :amount, :currency, :direction,
                            :transactedAt, :businessDate, :description, :mcc, :maskedCardRef, :categoryCode,
                            :status, :rulesetVersion, :overriddenAt)
                        on conflict (transaction_id) do nothing
                        """), row)
                        .update()
                == 1;
    }

    @Override
    public void update(ReadTransaction row) {
        int updated = bind(jdbc.sql("""
                        update read_transaction
                           set customer_id = :customerId, source = :source, source_txn_id = :sourceTxnId,
                               amount = :amount, currency = :currency, direction = :direction,
                               transacted_at = :transactedAt, business_date = :businessDate,
                               description = :description, mcc = :mcc, masked_card_ref = :maskedCardRef,
                               category_code = :categoryCode, categorisation_status = :status,
                               ruleset_version = :rulesetVersion, overridden_at = :overriddenAt
                         where transaction_id = :transactionId
                        """), row)
                .update();
        if (updated != 1) {
            throw new IllegalStateException("no read-model row to update: " + row.transactionId());
        }
    }

    private static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec statement, ReadTransaction row) {
        return statement
                .param("transactionId", row.transactionId())
                .param("customerId", row.customerId())
                .param("source", row.source().name())
                .param("sourceTxnId", row.sourceTxnId())
                .param("amount", row.amount())
                .param("currency", row.currency())
                .param("direction", row.direction().name())
                .param("transactedAt", row.transactedAt().atOffset(ZoneOffset.UTC))
                .param("businessDate", row.businessDate())
                .param("description", row.description())
                .param("mcc", row.mcc(), Types.CHAR)
                .param("maskedCardRef", row.maskedCardRef(), Types.VARCHAR)
                .param("categoryCode", row.categoryCode(), Types.VARCHAR)
                .param("status", row.status().name())
                .param("rulesetVersion", row.rulesetVersion(), Types.INTEGER)
                .param("overriddenAt", row.overriddenAt() == null ? null : row.overriddenAt().atOffset(ZoneOffset.UTC),
                        Types.TIMESTAMP_WITH_TIMEZONE);
    }

    static ReadTransaction row(ResultSet rs) throws SQLException {
        return new ReadTransaction(
                rs.getObject("transaction_id", UUID.class),
                rs.getObject("customer_id", UUID.class),
                ReadTransaction.Source.valueOf(rs.getString("source")),
                rs.getString("source_txn_id"),
                rs.getBigDecimal("amount"),
                rs.getString("currency"),
                ReadTransaction.Direction.valueOf(rs.getString("direction")),
                rs.getObject("transacted_at", OffsetDateTime.class).toInstant(),
                rs.getObject("business_date", LocalDate.class),
                rs.getString("description"),
                rs.getString("mcc"),
                rs.getString("masked_card_ref"),
                rs.getString("category_code"),
                CategorisationStatus.valueOf(rs.getString("categorisation_status")),
                rs.getObject("ruleset_version", Integer.class),
                instant(rs.getObject("overridden_at", OffsetDateTime.class)));
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
