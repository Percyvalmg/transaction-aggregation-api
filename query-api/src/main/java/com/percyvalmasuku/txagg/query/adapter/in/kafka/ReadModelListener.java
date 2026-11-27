package com.percyvalmasuku.txagg.query.adapter.in.kafka;

import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.query.application.ApplyTransition;
import com.percyvalmasuku.txagg.query.application.Transition;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.time.ZoneId;
import java.util.Objects;
import java.util.function.Function;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;

/**
 * Projects both events of a transaction into the read model, in consumer group {@code txagg.query}
 * (AD-6): {@code TransactionIngested} and {@code TransactionCategorised}, each on its own listener
 * container. It maps and validates the event and hands it to {@link ApplyTransition}, the one
 * writer; it writes nothing itself. A failure is the error handler's: invalid records go to the
 * dead-letter topic of their topic, anything else is retried.
 *
 * <p>Each projection's consume span (the listener's observation) is tagged with the event's
 * {@code transactionId} and {@code eventId}, so a transaction's trace can be found by its id
 * (AD-14); nothing else of the event is added to it.
 */
public class ReadModelListener {

    /** The consumer group of the read model. */
    public static final String GROUP_ID = "txagg.query";

    /** The container of the ingested topic; it kept the group's name as its id. */
    public static final String INGESTED_ID = GROUP_ID;

    /** The container of the categorised topic, in the same group. */
    public static final String CATEGORISED_ID = GROUP_ID + ".categorised";

    private static final Logger log = LoggerFactory.getLogger(ReadModelListener.class);

    private final ApplyTransition applyTransition;
    private final ZoneId businessZone;
    private final ObservationRegistry observations;

    public ReadModelListener(ApplyTransition applyTransition, ZoneId businessZone) {
        this(applyTransition, businessZone, ObservationRegistry.NOOP);
    }

    /** @param observations where the listener's consume observation is current */
    public ReadModelListener(ApplyTransition applyTransition, ZoneId businessZone, ObservationRegistry observations) {
        this.applyTransition = Objects.requireNonNull(applyTransition, "applyTransition");
        this.businessZone = Objects.requireNonNull(businessZone, "businessZone");
        this.observations = Objects.requireNonNull(observations, "observations");
    }

    @KafkaListener(id = INGESTED_ID, topics = Topics.TRANSACTION_INGESTED, groupId = GROUP_ID)
    public void onIngested(ConsumerRecord<String, Object> consumed) {
        apply(EventMapper.ingested(consumed.value(), businessZone), Transition::ingested, "TransactionIngested");
    }

    @KafkaListener(id = CATEGORISED_ID, topics = Topics.TRANSACTION_CATEGORISED, groupId = GROUP_ID)
    public void onCategorised(ConsumerRecord<String, Object> consumed) {
        apply(EventMapper.categorised(consumed.value(), businessZone), Transition::categorised,
                "TransactionCategorised");
    }

    private void apply(EventMapper.Mapped event, Function<ReadTransaction, Transition> transition, String type) {
        ReadTransaction arrived = event.transaction();
        tagConsumeSpan(arrived, event);
        ApplyTransition.Outcome outcome = applyTransition.apply(transition.apply(arrived));
        // Ids, source, the event's category code and version, and the outcome only: no amount,
        // description or card reference (NFR5).
        log.atInfo()
                .setMessage(() -> type + " applied to the read model")
                .addKeyValue("transactionId", arrived.transactionId())
                .addKeyValue("customerId", arrived.customerId())
                .addKeyValue("eventId", event.eventId())
                .addKeyValue("source", arrived.source())
                .addKeyValue("categoryCode", arrived.categoryCode())
                .addKeyValue("rulesetVersion", arrived.rulesetVersion())
                .addKeyValue("outcome", outcome)
                .log();
    }

    /** Ids only on the consume span: never the description or card reference of the event. */
    private void tagConsumeSpan(ReadTransaction arrived, EventMapper.Mapped event) {
        Observation consume = observations.getCurrentObservation();
        if (consume != null) {
            consume.highCardinalityKeyValue("transactionId", String.valueOf(arrived.transactionId()))
                    .highCardinalityKeyValue("eventId", String.valueOf(event.eventId()));
        }
    }
}
