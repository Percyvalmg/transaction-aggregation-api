package com.percyvalmasuku.txagg.ingestion.archfixture.config;

import java.util.Map;
import org.apache.kafka.clients.producer.KafkaProducer;

/** Violates the producer rule: a second producer, built by hand. */
public class ConfigConstructsKafkaProducer {

    Object producer() {
        return new KafkaProducer<String, String>(Map.of());
    }
}
