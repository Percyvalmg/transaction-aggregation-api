package com.percyvalmasuku.txagg.ingestion.archfixture.adapter.in;

import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;

/** Violates the producer rule: an inbound adapter that produces. */
public class InboundSendsWithProducer {

    void handle(Producer<String, String> producer) {
        producer.send(new ProducerRecord<>("topic", "value"));
    }
}
