package com.percyvalmasuku.txagg.query;

import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;

/** Synthetic read-model transactions for tests that apply them through the use case. */
final class ReadTransactions {

    static final ZoneId JOHANNESBURG = ZoneId.of("Africa/Johannesburg");

    private ReadTransactions() {}

    /** A new transaction as an ingested event carries it, its business date in Johannesburg. */
    static ReadTransaction pending(
            UUID customer, ReadTransaction.Source source, String currency, ReadTransaction.Direction direction,
            String amount, Instant transactedAt) {
        UUID id = UUID.randomUUID();
        return ReadTransaction.pending(
                id, customer, source, source.name() + "-" + id, new BigDecimal(amount), currency, direction,
                transactedAt, "Synthetic transaction", null, null, JOHANNESBURG);
    }
}
