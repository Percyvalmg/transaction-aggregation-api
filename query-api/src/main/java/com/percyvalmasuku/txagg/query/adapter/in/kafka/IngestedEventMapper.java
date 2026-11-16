package com.percyvalmasuku.txagg.query.adapter.in.kafka;

import com.percyvalmasuku.txagg.contracts.events.CanonicalTransaction;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.time.ZoneId;
import java.util.UUID;

/**
 * Maps a {@code TransactionIngested} event to the transaction the read model holds, validating
 * every field on the way: anything the contract or the read model forbids is an
 * {@link InvalidEventException}.
 */
final class IngestedEventMapper {

    private IngestedEventMapper() {}

    /**
     * @param event the record value; null for a record with no value
     * @param businessZone the zone of the business date
     * @throws InvalidEventException when the event is null or any field is invalid
     */
    static ReadTransaction toReadTransaction(TransactionIngested event, ZoneId businessZone) {
        if (event == null) {
            throw new InvalidEventException("record has no value");
        }
        uuid(event.getEventId(), "eventId");
        CanonicalTransaction transaction = event.getTransaction();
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
            throw new InvalidEventException("invalid TransactionIngested event: " + e.getMessage(), e);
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
