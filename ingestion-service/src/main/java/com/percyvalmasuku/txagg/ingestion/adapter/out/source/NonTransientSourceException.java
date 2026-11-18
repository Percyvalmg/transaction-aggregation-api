package com.percyvalmasuku.txagg.ingestion.adapter.out.source;

/**
 * A page fetch that failed for a reason trying again will not cure: the source answered a 4xx (or
 * any other non-2xx that is not a 5xx), returned a body that cannot be read or has the wrong shape,
 * left out the id or position the cursor is taken from, or the stored cursor cannot be read.
 *
 * <p>It fails that customer's unit with the cursor unchanged. It is not retried, and the source's
 * circuit breaker ignores it, so one customer's bad data cannot open the breaker for every customer
 * of the source. I/O errors, timeouts and 5xx answers are transient and are thrown as other
 * exceptions. The message names the kind of failure only: never a URL, a body or an id.
 */
public class NonTransientSourceException extends IllegalStateException {

    public NonTransientSourceException(String message) {
        super(message);
    }
}
