package com.percyvalmasuku.txagg.query.adapter.in.kafka;

/**
 * A record that was deserialised but does not describe a valid transaction. It never becomes valid
 * by retrying: the error handler sends it to the dead-letter topic at once. The message names the
 * broken field, never its value.
 */
public class InvalidEventException extends RuntimeException {

    public InvalidEventException(String message) {
        super(message);
    }

    public InvalidEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
