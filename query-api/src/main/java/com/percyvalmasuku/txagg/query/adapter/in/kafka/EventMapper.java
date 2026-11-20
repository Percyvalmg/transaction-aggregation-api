package com.percyvalmasuku.txagg.query.adapter.in.kafka;

import com.percyvalmasuku.txagg.contracts.events.CanonicalTransaction;
import com.percyvalmasuku.txagg.contracts.events.TransactionCategorised;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.time.ZoneId;
import java.util.UUID;

/**
 * Maps the two events of a transaction to the transaction the read model holds, validating every
 * field on the way: anything the contract or the read model forbids, including a record value of
 * another type, is an {@link InvalidEventException}. Both events embed the same
 * {@code CanonicalTransaction}, mapped by one method, so either event gives the same transaction.
 */
final class EventMapper {

    private EventMapper() {}

    /** An event as the listeners log it: its id and the transaction it carries. */
    record Mapped(String eventId, ReadTransaction transaction) {}

    /**
     * A {@code TransactionIngested} event as a {@code PENDING} transaction.
     *
     * @param value the record value; null for a record with no value
     * @param businessZone the zone of the business date
     * @throws InvalidEventException when the value is not a valid {@code TransactionIngested}
     */
    static Mapped ingested(Object value, ZoneId businessZone) {
        TransactionIngested event = valueOf(value, TransactionIngested.class);
        return new Mapped(eventId(event.getEventId()), pending(event.getTransaction(), businessZone));
    }

    /**
     * A {@code TransactionCategorised} event as its embedded transaction, {@code CATEGORISED} with
     * the event's category code and rule-set version.
     *
     * @param value the record value; null for a record with no value
     * @param businessZone the zone of the business date
     * @throws InvalidEventException when the value is not a valid {@code TransactionCategorised}
     */
    static Mapped categorised(Object value, ZoneId businessZone) {
        TransactionCategorised event = valueOf(value, TransactionCategorised.class);
        String eventId = eventId(event.getEventId());
        ReadTransaction pending = pending(event.getTransaction(), businessZone);
        try {
            return new Mapped(eventId, pending.categorised(event.getCategoryCode(), event.getRulesetVersion()));
        } catch (IllegalArgumentException e) {
            throw new InvalidEventException("invalid TransactionCategorised event: " + e.getMessage(), e);
        }
    }

    private static <T> T valueOf(Object value, Class<T> type) {
        if (value == null) {
            throw new InvalidEventException("record has no value");
        }
        if (!type.isInstance(value)) {
            throw new InvalidEventException("record value is not a " + type.getSimpleName());
        }
        return type.cast(value);
    }

    private static String eventId(String eventId) {
        uuid(eventId, "eventId");
        return eventId;
    }

    private static ReadTransaction pending(CanonicalTransaction transaction, ZoneId businessZone) {
        if (transaction == null) {
            throw new InvalidEventException("event has no transaction");
        }
        try {
            return ReadTransaction.pending(
                    uuid(transaction.getTransactionId(), "transactionId"),
                    uuid(transaction.getCustomerId(), "customerId"),
                    enumValue(ReadTransaction.Source.class, transaction.getSource(), "source"),
                    transaction.getSourceTxnId(),
                    transaction.getAmount(),
                    transaction.getCurrency(),
                    enumValue(ReadTransaction.Direction.class, transaction.getDirection(), "direction"),
                    transaction.getTransactedAt(),
                    transaction.getDescription(),
                    transaction.getMcc(),
                    transaction.getMaskedCardRef(),
                    businessZone);
        } catch (IllegalArgumentException e) {
            throw new InvalidEventException("invalid transaction: " + e.getMessage(), e);
        }
    }

    /** A lower-case UUID string, as the contract defines ids (AD-5); anything else is invalid. */
    static UUID uuid(String value, String field) {
        if (value == null) {
            throw new InvalidEventException(field + " is required");
        }
        UUID uuid;
        try {
            uuid = UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new InvalidEventException(field + " is not a UUID", e);
        }
        // UUID.toString is canonical and lower-case: an upper-case or abbreviated form differs.
        if (!uuid.toString().equals(value)) {
            throw new InvalidEventException(field + " is not a lower-case UUID string");
        }
        return uuid;
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, Enum<?> value, String field) {
        if (value == null) {
            throw new InvalidEventException(field + " is required");
        }
        try {
            return Enum.valueOf(type, value.name());
        } catch (IllegalArgumentException e) {
            throw new InvalidEventException(field + " has an unknown symbol", e);
        }
    }
}
