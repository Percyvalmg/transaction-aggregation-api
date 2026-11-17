package com.percyvalmasuku.txagg.ingestion.archfixture.adapter.out.messaging;

import org.springframework.kafka.core.KafkaOperations;

/** Violates: only the relay produces, even within adapter.out.messaging. */
public class MessagingSendsBesideTheRelay {

    void publish(KafkaOperations<String, String> kafka) {
        kafka.send("topic", "value");
    }
}
