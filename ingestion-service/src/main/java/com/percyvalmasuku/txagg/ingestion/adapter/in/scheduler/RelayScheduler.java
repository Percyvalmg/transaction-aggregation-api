package com.percyvalmasuku.txagg.ingestion.adapter.in.scheduler;

import com.percyvalmasuku.txagg.ingestion.application.OutboxRelay;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Publishes one outbox batch every {@code txagg.outbox.relay-interval} after the previous batch
 * ended, so batches never overlap. A failed batch is logged by failure type only; its rows stay
 * pending and the next batch retries them. Absent when {@code txagg.outbox.relay.enabled=false}.
 */
public class RelayScheduler {

    private static final Logger log = LoggerFactory.getLogger(RelayScheduler.class);

    private final OutboxRelay relay;

    public RelayScheduler(OutboxRelay relay) {
        this.relay = Objects.requireNonNull(relay, "relay");
    }

    @Scheduled(fixedDelayString = "${txagg.outbox.relay-interval}")
    public void publishBatch() {
        try {
            relay.publishBatch();
        } catch (RuntimeException e) {
            // Types only: an exception message may carry event data (NFR5).
            Throwable cause = e.getCause() == null ? e : e.getCause();
            log.atWarn().log("Outbox batch failed ({}, caused by {}); its rows stay pending for the next batch",
                    e.getClass().getSimpleName(), cause.getClass().getSimpleName());
        }
    }
}
