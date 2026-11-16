package com.percyvalmasuku.txagg.ingestion.application;

/**
 * The port that publishes pending outbox rows (AD-4). Its adapter is the only class of the service
 * that produces to Kafka.
 */
public interface OutboxRelay {

    /**
     * Publishes one batch of pending outbox rows, oldest first, and marks them published once every
     * event is acknowledged, all in one local transaction. On any failure nothing is marked and the
     * rows stay pending for the next batch; events already acknowledged are then sent again
     * (at-least-once).
     *
     * @return how many rows were published; 0 when none was pending
     * @throws RuntimeException when the batch could not be published; nothing was marked
     */
    int publishBatch();
}
