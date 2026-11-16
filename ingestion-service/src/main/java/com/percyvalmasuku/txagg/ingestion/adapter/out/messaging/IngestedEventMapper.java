package com.percyvalmasuku.txagg.ingestion.adapter.out.messaging;

import com.percyvalmasuku.txagg.contracts.events.CanonicalTransaction;
import com.percyvalmasuku.txagg.contracts.events.Direction;
import com.percyvalmasuku.txagg.contracts.events.Source;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.UUID;

/**
 * Builds the {@code TransactionIngested} event of an outbox row. The row and the transaction it
 * joins never change, so every send of a row carries the same event.
 */
final class IngestedEventMapper {

    /** The scale of the Avro {@code decimal(19,4)} amount. */
    static final int AMOUNT_SCALE = 4;

    private IngestedEventMapper() {}

    static TransactionIngested toEvent(OutboxRow row) {
        return TransactionIngested.newBuilder()
                .setEventId(id(row.eventId()))
                .setOccurredAt(millis(row.occurredAt()))
                .setTransaction(CanonicalTransaction.newBuilder()
                        .setTransactionId(id(row.transactionId()))
                        .setCustomerId(id(row.customerId()))
                        .setSource(Source.valueOf(row.source()))
                        .setSourceTxnId(row.sourceTxnId())
                        .setAmount(amount(row.amount()))
                        .setCurrency(row.currency())
                        .setDirection(Direction.valueOf(row.direction()))
                        .setTransactedAt(millis(row.transactedAt()))
                        .setDescription(row.description())
                        .setMcc(row.mcc())
                        .setMaskedCardRef(row.maskedCardRef())
                        .build())
                .build();
    }

    /** The record key: the customer id as a lower-case UUID string (AD-5). */
    static String key(OutboxRow row) {
        return id(row.customerId());
    }

    private static String id(UUID id) {
        return id.toString().toLowerCase(Locale.ROOT);
    }

    /** Avro writes a decimal only at its declared scale; a stored amount never needs rounding. */
    private static BigDecimal amount(BigDecimal amount) {
        return amount.setScale(AMOUNT_SCALE);
    }

    /** {@code timestamp-millis}: the stored microseconds are dropped, never rounded up. */
    private static Instant millis(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MILLIS);
    }
}
