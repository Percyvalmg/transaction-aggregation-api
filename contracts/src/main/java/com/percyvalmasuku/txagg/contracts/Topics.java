package com.percyvalmasuku.txagg.contracts;

/**
 * Topic names (AD-5). A topic is declared by its sole producer; a breaking change of its event means
 * a new {@code .vN} topic.
 */
public final class Topics {

    /** {@code TransactionIngested} events, produced only by ingestion-service's outbox relay. */
    public static final String TRANSACTION_INGESTED = "txagg.transaction.ingested.v1";

    /** {@code TransactionCategorised} events, produced only by categoriser-service. */
    public static final String TRANSACTION_CATEGORISED = "txagg.transaction.categorised.v1";

    private Topics() {}
}
