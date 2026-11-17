package com.percyvalmasuku.txagg.ingestion.adapter.out.messaging;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A pending outbox row joined with the canonical transaction it announces: everything the event
 * is built from.
 *
 * @param id the outbox row's id; batches are taken in its order
 * @param traceparent the ingest span's W3C trace context; null when stored outside a span
 * @param mcc merchant category code (ISO 18245); nullable
 * @param maskedCardRef nullable
 */
record OutboxRow(
        long id,
        UUID eventId,
        Instant occurredAt,
        String traceparent,
        UUID transactionId,
        UUID customerId,
        String source,
        String sourceTxnId,
        BigDecimal amount,
        String currency,
        String direction,
        Instant transactedAt,
        String description,
        String mcc,
        String maskedCardRef) {}
