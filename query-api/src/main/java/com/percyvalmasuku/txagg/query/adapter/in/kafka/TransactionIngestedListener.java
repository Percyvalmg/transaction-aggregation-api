package com.percyvalmasuku.txagg.query.adapter.in.kafka;

import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import com.percyvalmasuku.txagg.query.application.ApplyTransition;
import com.percyvalmasuku.txagg.query.application.Transition;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.time.ZoneId;
import java.util.Objects;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;

/**
 * Projects {@code TransactionIngested} events into the read model, in consumer group
 * {@code txagg.query} (AD-6). It maps and validates the event and hands it to
 * {@link ApplyTransition}; it writes nothing itself. A failure is the error handler's: invalid
 * records go to the dead-letter topic, anything else is retried.
 */
public class TransactionIngestedListener {

    /** The consumer group of the read model. */
    public static final String GROUP_ID = "txagg.query";

    private static final Logger log = LoggerFactory.getLogger(TransactionIngestedListener.class);

    private final ApplyTransition applyTransition;
    private final ZoneId businessZone;

    public TransactionIngestedListener(ApplyTransition applyTransition, ZoneId businessZone) {
        this.applyTransition = Objects.requireNonNull(applyTransition, "applyTransition");
        this.businessZone = Objects.requireNonNull(businessZone, "businessZone");
    }

    @KafkaListener(id = GROUP_ID, topics = Topics.TRANSACTION_INGESTED, groupId = GROUP_ID)
    public void on(ConsumerRecord<String, TransactionIngested> consumed) {
        TransactionIngested event = consumed.value();
        ReadTransaction arrived = IngestedEventMapper.toReadTransaction(event, businessZone);
        ApplyTransition.Outcome outcome = applyTransition.apply(Transition.ingested(arrived));
        // Ids, source and outcome only: no amount, description or card reference in logs (NFR5).
        log.atInfo()
                .setMessage("TransactionIngested applied to the read model")
                .addKeyValue("transactionId", arrived.transactionId())
                .addKeyValue("customerId", arrived.customerId())
                .addKeyValue("eventId", event.getEventId())
                .addKeyValue("source", arrived.source())
                .addKeyValue("outcome", outcome)
                .log();
    }
}
