package com.percyvalmasuku.txagg.ingestion.application;

/**
 * What storing one page did.
 *
 * @param inserted transactions newly stored; the rest of the page was already stored
 * @param lastOutboxId the highest id of the outbox rows written for the page; 0 when none was
 */
public record StoredPage(int inserted, long lastOutboxId) {

    public StoredPage {
        if (inserted < 0 || lastOutboxId < 0) {
            throw new IllegalArgumentException("a stored page counts nothing negative");
        }
    }
}
