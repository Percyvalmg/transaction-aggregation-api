package com.percyvalmasuku.txagg.ingestion.archfixture.application;

import org.springframework.kafka.core.KafkaTemplate;

class ApplicationUsesSpringKafka {
    KafkaTemplate<String, String> template;
}
