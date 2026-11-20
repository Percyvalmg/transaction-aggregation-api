package com.percyvalmasuku.txagg.categoriser.adapter.in.kafka;

/**
 * An ingested record that deserialised but cannot be categorised. Retrying never fixes it, so the
 * error handler dead-letters it at once. The message names the field at fault, never its value.
 */
public class InvalidEventException extends RuntimeException {

    public InvalidEventException(String message) {
        super(message);
    }
}
