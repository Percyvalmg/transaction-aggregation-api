package com.percyvalmasuku.txagg.query.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How the service declares the topics it alone produces to, its two dead-letter topics, bound from
 * {@code txagg.kafka.*} (environment variables {@code TXAGG_KAFKA_PARTITIONS} and
 * {@code TXAGG_KAFKA_REPLICATION_FACTOR}). The other {@code txagg.kafka.*} keys, such as the
 * bootstrap servers, are read elsewhere.
 *
 * @param partitions partitions of {@code txagg.transaction.ingested.v1.txagg.query.dlt} and
 *     {@code txagg.transaction.categorised.v1.txagg.query.dlt}; as many as the ingested and
 *     categorised topics, so a dead letter keeps the partition of its record
 * @param replicationFactor replicas of each partition; 1 on the single local broker
 */
@ConfigurationProperties("txagg.kafka")
public record TopicProperties(@DefaultValue("3") int partitions, @DefaultValue("1") short replicationFactor) {

    public TopicProperties {
        if (partitions < 1) {
            throw new IllegalArgumentException("txagg.kafka.partitions must be a positive integer");
        }
        if (replicationFactor < 1) {
            throw new IllegalArgumentException("txagg.kafka.replication-factor must be a positive integer");
        }
    }
}
