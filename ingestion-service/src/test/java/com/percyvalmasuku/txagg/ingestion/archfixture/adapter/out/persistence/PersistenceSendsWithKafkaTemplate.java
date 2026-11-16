package com.percyvalmasuku.txagg.ingestion.archfixture.adapter.out.persistence;

import org.springframework.kafka.core.KafkaTemplate;

/** Violates the producer rule: a store that publishes besides the outbox (a dual write). */
public class PersistenceSendsWithKafkaTemplate {

    void store(KafkaTemplate<String, String> kafka) {
        kafka.send("topic", "value");
    }
}
