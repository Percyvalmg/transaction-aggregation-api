package com.percyvalmasuku.txagg.ingestion.adapter.out.source;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import org.springframework.web.client.RestClientException;

/** How the source adapters fail a fetch on a non-2xx answer or a call that could not be made. */
public final class SourceFailures {

    private static final int MAX_CAUSE_DEPTH = 16;

    private SourceFailures() {}

    /**
     * A 5xx is transient: the source may answer on a later attempt. Any other non-2xx, such as the
     * 400 for a position the source does not know, is not. The message names the status only, never
     * the URL or the body.
     *
     * @param source the source as named in messages, such as {@code "the POS source"}
     */
    public static IllegalStateException forStatus(String source, int status) {
        String message = source + " answered " + status;
        if (status >= 500 && status <= 599) {
            return new IllegalStateException(message);
        }
        return new NonTransientSourceException(message);
    }

    /**
     * A call that could not be made or read, which is transient: a {@link SourceTimeoutException}
     * when the connection or the response timed out, any other I/O failure otherwise. Only the kind
     * of failure is kept: the client's message names the URL.
     *
     * @param source the source as named in messages, such as {@code "the POS source"}
     */
    public static IllegalStateException unreachable(String source, RestClientException failure) {
        String message = source + " could not be read (" + failure.getClass().getSimpleName() + ")";
        if (timedOut(failure)) {
            return new SourceTimeoutException(message);
        }
        return new IllegalStateException(message);
    }

    private static boolean timedOut(Throwable failure) {
        Throwable t = failure;
        // Bounded, so a cyclic cause chain cannot loop for ever.
        for (int depth = 0; t != null && depth < MAX_CAUSE_DEPTH; depth++, t = t.getCause()) {
            if (t instanceof HttpTimeoutException || t instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }
}
