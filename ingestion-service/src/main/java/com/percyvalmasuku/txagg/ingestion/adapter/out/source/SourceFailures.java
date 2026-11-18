package com.percyvalmasuku.txagg.ingestion.adapter.out.source;

/** How the source adapters fail a fetch on a non-2xx answer. */
public final class SourceFailures {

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
}
