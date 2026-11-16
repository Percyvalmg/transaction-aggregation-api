package com.percyvalmasuku.txagg.ingestion.archfixture.config;

import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;

/** Allowed: wiring the relay's template is not producing. */
public class ConfigWiresKafkaTemplate {

    KafkaTemplate<String, String> template(ProducerFactory<String, String> factory) {
        return new KafkaTemplate<>(factory);
    }
}
