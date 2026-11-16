package com.percyvalmasuku.txagg.ingestion.adapter.out.messaging;

/** A batch of outbox rows was not acknowledged in full; it rolled back and its rows stay pending. */
public class OutboxPublishException extends RuntimeException {

    OutboxPublishException(String message, Throwable cause) {
        super(message, cause);
    }
}
