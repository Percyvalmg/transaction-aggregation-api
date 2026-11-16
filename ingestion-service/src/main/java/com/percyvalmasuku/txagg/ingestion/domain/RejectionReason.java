package com.percyvalmasuku.txagg.ingestion.domain;

/** Why a source record could not become a canonical transaction. */
public enum RejectionReason {
    MISSING_TRANSACTION_ID,
    /** Contains a NUL character or is longer than 255 characters. */
    MALFORMED_TRANSACTION_ID,
    UNREADABLE_AMOUNT,
    NON_POSITIVE_AMOUNT,
    TOO_MANY_DECIMAL_PLACES,
    AMOUNT_TOO_LARGE,
    UNKNOWN_CURRENCY,
    UNREADABLE_TIMESTAMP,
    MISSING_DIRECTION,
    MISSING_DESCRIPTION,
    /** Contains a NUL character, which PostgreSQL text cannot hold. */
    MALFORMED_DESCRIPTION,
    MALFORMED_MCC,
    MALFORMED_MASKED_CARD_REF
}
