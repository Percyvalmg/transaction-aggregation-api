package com.percyvalmasuku.txagg.ingestion.archfixture.config;

import org.springframework.kafka.core.ProducerFactory;

/** Violates the producer rule: a producer taken from the factory outside the relay. */
public class ConfigCreatesProducer {

    Object producer(ProducerFactory<String, String> factory) {
        return factory.createProducer();
    }
}
