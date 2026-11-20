package com.percyvalmasuku.txagg.categoriser.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The topics the categoriser declares and how long it waits for a produce, bound from
 * {@code txagg.kafka.*} ({@code TXAGG_KAFKA_PARTITIONS}, {@code TXAGG_KAFKA_REPLICATION_FACTOR},
 * {@code TXAGG_KAFKA_SEND_TIMEOUT}). Other {@code txagg.kafka.*} keys are read elsewhere.
 *
 * @param partitions of the categorised topic and of the dead-letter topic; as many as the ingested
 *     topic, so a dead letter keeps the partition of its record
 * @param replicationFactor replicas of each partition; 1 on the single local broker
 * @param sendTimeout how long a produce may block and wait for its acknowledgement before the
 *     consumed record is retried; well below {@code max.poll.interval.ms}
 */
@ConfigurationProperties("txagg.kafka")
public record CategorisedEventsProperties(
        @DefaultValue("3") int partitions,
        @DefaultValue("1") short replicationFactor,
        @DefaultValue("30s") Duration sendTimeout) {

    public CategorisedEventsProperties {
        if (partitions < 1 || replicationFactor < 1) {
            throw new IllegalArgumentException("txagg.kafka.partitions and replication-factor must be positive");
        }
        // A send may block this long for metadata, then wait as long again for its acknowledgement:
        // twice 1 minute plus the 30 s back-off stays below max.poll.interval.ms (5 minutes).
        if (sendTimeout == null || !sendTimeout.isPositive() || sendTimeout.compareTo(Duration.ofMinutes(1)) > 0) {
            throw new IllegalArgumentException("txagg.kafka.send-timeout must be positive and at most 1 minute");
        }
    }
}
