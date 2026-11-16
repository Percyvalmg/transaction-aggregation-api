package com.percyvalmasuku.txagg.query.archfixture.application;

import org.springframework.kafka.core.KafkaTemplate;

class ApplicationUsesSpringKafka {
    KafkaTemplate<String, String> template;
}
