package com.percyvalmasuku.txagg.ingestion.adapter.out.source;

/**
 * A page fetch that failed because the source did not connect or answer within the adapter's
 * timeouts. Transient like any other I/O failure: it is retried and counts towards the source's
 * circuit breaker. The message names the kind of failure only: never a URL, a body or an id.
 */
public class SourceTimeoutException extends IllegalStateException {

    public SourceTimeoutException(String message) {
        super(message);
    }
}
