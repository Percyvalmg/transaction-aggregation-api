package com.percyvalmasuku.txagg.ingestion.archfixture.adapter.out.messaging;

import org.springframework.kafka.core.KafkaOperations;

/** Allowed: the relay is the one class that produces. */
public class KafkaOutboxRelay {

    void publish(KafkaOperations<String, String> kafka) {
        kafka.send("topic", "value");
    }
}
