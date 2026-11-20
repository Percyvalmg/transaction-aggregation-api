package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * One transaction of one customer by its id (AD-13: read endpoints call it directly), read with the
 * list's select so it has the same shape. A transaction of another customer is not found, exactly
 * as an id nobody has (AD-10).
 */
@Repository
public class TransactionByIdQuery {

    private static final String BY_ID = TransactionSelect.OF_CUSTOMER + " and transaction_id = :transactionId";

    private final JdbcClient jdbc;

    public TransactionByIdQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The transaction {@code transactionId} of {@code customerId}; empty when that customer has none. */
    public Optional<TransactionRow> find(UUID customerId, UUID transactionId) {
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(transactionId, "transactionId");
        return jdbc.sql(BY_ID)
                .param("customerId", customerId)
                .param("transactionId", transactionId)
                .query(TransactionSelect.ROW)
                .optional();
    }
}
