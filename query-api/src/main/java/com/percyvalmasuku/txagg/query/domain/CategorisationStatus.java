package com.percyvalmasuku.txagg.query.domain;

/** Where a read-model transaction stands in categorisation (FR18). */
public enum CategorisationStatus {
    /** Ingested, not yet categorised: no category. Never shown as "Uncategorised". */
    PENDING,
    /** Categorised by the rule set. */
    CATEGORISED,
    /** Category set by the customer, over the rule set's. */
    OVERRIDDEN
}
