package com.percyvalmasuku.txagg.categoriser.adapter.in.kafka;

import com.percyvalmasuku.txagg.categoriser.domain.Categorisation;
import com.percyvalmasuku.txagg.categoriser.domain.TransactionToCategorise;
import com.percyvalmasuku.txagg.contracts.events.CanonicalTransaction;
import com.percyvalmasuku.txagg.contracts.events.TransactionCategorised;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The two ends of categorising one ingested event: what the rules may read of it, checked on the
 * way in, and the categorised event that embeds its transaction unmodified (AD-5).
 */
final class IngestedEvents {

    /** Ids are lower-case UUID strings (AD-5); an upper-case or abbreviated form is invalid. */
    private static final Pattern LOWER_CASE_UUID =
            Pattern.compile("[0-9a-f]{8}+(?:-[0-9a-f]{4}+){3}+-[0-9a-f]{12}+");

    private IngestedEvents() {}

    /**
     * @param value the record value; null for a record without one, and of another type when the
     *     registry resolved a schema other than {@code TransactionIngested}
     * @throws InvalidEventException when the value is not an event, the event has no transaction or
     *     an id is not a lower-case UUID
     */
    static TransactionToCategorise toCategorise(Object value) {
        if (value == null) {
            throw new InvalidEventException("record has no value");
        }
        if (!(value instanceof TransactionIngested event)) {
            throw new InvalidEventException("value is not a TransactionIngested event");
        }
        id(event.getEventId(), "eventId");
        CanonicalTransaction transaction = event.getTransaction();
        if (transaction == null) {
            throw new InvalidEventException("event has no transaction");
        }
        id(transaction.getTransactionId(), "transactionId");
        UUID customerId = id(transaction.getCustomerId(), "customerId");
        return new TransactionToCategorise(customerId, transaction.getMcc(), transaction.getDescription());
    }

    /**
     * The categorised event of a valid ingested event. Its id is derived from the ingested event's id
     * and the ruleset version, so a redelivered ingested event yields the same categorised event id.
     */
    static TransactionCategorised categorised(
            TransactionIngested ingested, Categorisation categorisation, Instant occurredAt) {
        String name = ingested.getEventId() + "/" + categorisation.rulesetVersion();
        return TransactionCategorised.newBuilder()
                .setEventId(UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)).toString())
                .setOccurredAt(occurredAt)
                .setTransaction(ingested.getTransaction())
                .setCategoryCode(categorisation.categoryCode().value())
                .setStrategyId(categorisation.strategyId().value())
                .setRulesetVersion(categorisation.rulesetVersion())
                .build();
    }

    private static UUID id(String value, String field) {
        if (value == null || !LOWER_CASE_UUID.matcher(value).matches()) {
            throw new InvalidEventException(field + " is not a lower-case UUID");
        }
        return UUID.fromString(value);
    }
}
