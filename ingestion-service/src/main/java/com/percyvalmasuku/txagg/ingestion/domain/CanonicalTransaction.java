package com.percyvalmasuku.txagg.ingestion.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A source record in canonical form (FR6), as produced by {@link CanonicalCandidate#normalise}.
 * The store gives it an id at first insert; after that it never changes.
 *
 * @param amount positive, scale 4, at most 15 integer digits ({@code numeric(19,4)})
 * @param currency ISO 4217 code
 * @param transactedAt the instant of the transaction, UTC
 * @param mcc merchant category code (ISO 18245), four digits, leading zeros kept; card only, otherwise null
 * @param maskedCardRef {@code ****1234}, or null
 */
public record CanonicalTransaction(
        Source source,
        String sourceTxnId,
        UUID customerId,
        BigDecimal amount,
        String currency,
        Direction direction,
        Instant transactedAt,
        String description,
        String mcc,
        String maskedCardRef) {

    public CanonicalTransaction {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(sourceTxnId, "sourceTxnId");
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(transactedAt, "transactedAt");
        Objects.requireNonNull(description, "description");
    }

    /** Never prints the description or the card reference (NFR5). */
    @Override
    public String toString() {
        return "CanonicalTransaction[source=" + source + ", sourceTxnId=" + sourceTxnId
                + ", customerId=" + customerId + "]";
    }
}
