package com.percyvalmasuku.txagg.ingestion.adapter.out.source.card;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

/**
 * How the card adapter reaches the {@code CARD} source. The adapter builds its own HTTP client from
 * these, so its timeouts are its own and no other source shares them (AD-12).
 *
 * @param baseUrl where {@code /card/transactions} is served, without a query string
 * @param connectTimeout longest wait for a connection
 * @param responseTimeout longest wait for the response once the request is sent
 */
public record CardSourceSettings(URI baseUrl, Duration connectTimeout, Duration responseTimeout) {

    public CardSourceSettings {
        Objects.requireNonNull(baseUrl, "baseUrl");
        if (!baseUrl.isAbsolute()
                || !("http".equals(baseUrl.getScheme()) || "https".equals(baseUrl.getScheme()))
                || baseUrl.getRawQuery() != null) {
            throw new IllegalArgumentException("the card base URL must be an absolute http(s) URL without a query");
        }
        requirePositive(connectTimeout, "connectTimeout");
        requirePositive(responseTimeout, "responseTimeout");
    }

    private static void requirePositive(Duration duration, String name) {
        if (duration == null || duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException(name + " must be a positive duration");
        }
    }
}
