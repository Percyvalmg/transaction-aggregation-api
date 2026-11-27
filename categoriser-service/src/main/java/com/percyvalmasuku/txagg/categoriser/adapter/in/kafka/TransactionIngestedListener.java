package com.percyvalmasuku.txagg.categoriser.adapter.in.kafka;

import com.percyvalmasuku.txagg.categoriser.domain.Categorisation;
import com.percyvalmasuku.txagg.categoriser.domain.CategorisationChain;
import com.percyvalmasuku.txagg.categoriser.domain.TransactionToCategorise;
import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.contracts.events.TransactionCategorised;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaOperations;

/**
 * Categorises every {@code TransactionIngested} event, in consumer group {@code txagg.categoriser},
 * and publishes one {@code TransactionCategorised} event for it, keyed by the customer id (AD-5).
 *
 * <p>The categoriser keeps no per-transaction state and has no outbox (AD-4): the handler returns
 * only once the produce is acknowledged, so the consumed offset is committed after it and never
 * before. Any failure is the error handler's: invalid records go to the dead-letter topic, anything
 * else, an unacknowledged produce included, is retried.
 *
 * <p>The consume span (the listener's observation) is tagged with the event's {@code transactionId}
 * and {@code eventId}, so a transaction's trace can be found by its id (AD-14); nothing else of the
 * event is added to it.
 */
public class TransactionIngestedListener {

    /** The categoriser's consumer group. */
    public static final String GROUP_ID = "txagg.categoriser";

    /** Counts categorised events by the strategy that decided them. */
    public static final String OUTCOMES = "txagg.categoriser.categorised";

    private static final Logger log = LoggerFactory.getLogger(TransactionIngestedListener.class);

    private final CategorisationChain chain;
    private final KafkaOperations<String, TransactionCategorised> producer;
    private final Duration sendTimeout;
    private final Clock clock;
    private final MeterRegistry meters;
    private final ObservationRegistry observations;

    /**
     * @param sendTimeout how long to wait for the acknowledgement before the record is retried
     */
    public TransactionIngestedListener(
            CategorisationChain chain,
            KafkaOperations<String, TransactionCategorised> producer,
            Duration sendTimeout,
            Clock clock,
            MeterRegistry meters) {
        this(chain, producer, sendTimeout, clock, meters, ObservationRegistry.NOOP);
    }

    /**
     * @param sendTimeout how long to wait for the acknowledgement before the record is retried
     * @param observations where the listener's consume observation is current
     */
    public TransactionIngestedListener(
            CategorisationChain chain,
            KafkaOperations<String, TransactionCategorised> producer,
            Duration sendTimeout,
            Clock clock,
            MeterRegistry meters,
            ObservationRegistry observations) {
        this.chain = Objects.requireNonNull(chain, "chain");
        this.producer = Objects.requireNonNull(producer, "producer");
        this.sendTimeout = Objects.requireNonNull(sendTimeout, "sendTimeout");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.meters = Objects.requireNonNull(meters, "meters");
        this.observations = Objects.requireNonNull(observations, "observations");
    }

    @KafkaListener(id = GROUP_ID, topics = Topics.TRANSACTION_INGESTED, groupId = GROUP_ID)
    public void on(ConsumerRecord<String, ?> consumed) throws ExecutionException, TimeoutException {
        TransactionToCategorise transaction = IngestedEvents.toCategorise(consumed.value());
        TransactionIngested ingested = (TransactionIngested) consumed.value();
        tagConsumeSpan(ingested);
        Categorisation categorisation = chain.categorise(transaction);
        TransactionCategorised event = IngestedEvents.categorised(ingested, categorisation, clock.instant());
        String customerId = transaction.customerId().toString();

        try {
            producer.send(Topics.TRANSACTION_CATEGORISED, customerId, event)
                    .get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for the acknowledgement", e);
        }

        Counter.builder(OUTCOMES)
                .description("Categorised events published, by deciding strategy")
                .tag("strategy", categorisation.strategyId().value())
                .register(meters)
                .increment();
        // Ids, source and the category code only: the description the rules read is never logged (NFR5).
        log.atInfo()
                .setMessage("TransactionCategorised published")
                .addKeyValue("transactionId", ingested.getTransaction().getTransactionId())
                .addKeyValue("customerId", customerId)
                .addKeyValue("eventId", ingested.getEventId())
                .addKeyValue("source", ingested.getTransaction().getSource())
                .addKeyValue("categoryCode", event.getCategoryCode())
                .log();
    }

    /** Ids only on the consume span: never the description or card reference of the event. */
    private void tagConsumeSpan(TransactionIngested ingested) {
        Observation consume = observations.getCurrentObservation();
        if (consume != null) {
            consume.highCardinalityKeyValue("transactionId", ingested.getTransaction().getTransactionId())
                    .highCardinalityKeyValue("eventId", ingested.getEventId());
        }
    }
}
