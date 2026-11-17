package com.percyvalmasuku.txagg.ingestion.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of ingestion, bound from {@code txagg.ingestion.*} (environment variables
 * {@code TXAGG_INGESTION_*}, documented in {@code .env.example}).
 *
 * @param cursorLease how long a unit of work holds a cursor; a unit that dies holding it blocks the
 *     cursor for at most this long
 * @param pollInterval time between the end of one poll round and the start of the next
 * @param scheduler the trigger of poll rounds
 * @param card how the {@code CARD} source is reached
 * @param eft how the {@code EFT} source is reached
 */
@ConfigurationProperties("txagg.ingestion")
public record IngestionProperties(
        Duration cursorLease, Duration pollInterval, @DefaultValue Scheduler scheduler, Card card, Eft eft) {

    public IngestionProperties {
        requirePositive(cursorLease, "txagg.ingestion.cursor-lease");
        requirePositive(pollInterval, "txagg.ingestion.poll-interval");
        if (card == null) {
            throw new IllegalArgumentException("txagg.ingestion.card.* must be set");
        }
        if (eft == null) {
            throw new IllegalArgumentException("txagg.ingestion.eft.* must be set");
        }
    }

    /** @param enabled whether poll rounds run on their own; tests switch it off */
    public record Scheduler(@DefaultValue("true") boolean enabled) {}

    /**
     * @param baseUrl where the card source is served
     * @param connectTimeout longest wait for a connection to the card source
     * @param responseTimeout longest wait for the card source's response
     */
    public record Card(URI baseUrl, Duration connectTimeout, Duration responseTimeout) {

        public Card {
            if (baseUrl == null) {
                throw new IllegalArgumentException("txagg.ingestion.card.base-url must be set");
            }
            requirePositive(connectTimeout, "txagg.ingestion.card.connect-timeout");
            requirePositive(responseTimeout, "txagg.ingestion.card.response-timeout");
        }
    }

    /**
     * @param baseUrl where the EFT source is served
     * @param connectTimeout longest wait for a connection to the EFT source
     * @param responseTimeout longest wait for the EFT source's response
     */
    public record Eft(URI baseUrl, Duration connectTimeout, Duration responseTimeout) {

        public Eft {
            if (baseUrl == null) {
                throw new IllegalArgumentException("txagg.ingestion.eft.base-url must be set");
            }
            requirePositive(connectTimeout, "txagg.ingestion.eft.connect-timeout");
            requirePositive(responseTimeout, "txagg.ingestion.eft.response-timeout");
        }
    }

    private static void requirePositive(Duration duration, String property) {
        if (duration == null || duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException(property + " must be a positive duration");
        }
    }
}
