package com.percyvalmasuku.txagg.categoriser.archfixture.application;

import org.springframework.kafka.core.KafkaTemplate;

class ApplicationUsesSpringKafka {
    KafkaTemplate<String, String> template;
}
