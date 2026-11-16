package com.percyvalmasuku.txagg.ingestion.adapter.in.scheduler;

import com.percyvalmasuku.txagg.ingestion.application.PollRegisteredCustomers;
import java.util.Objects;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Runs a poll round every {@code txagg.ingestion.poll-interval} after the previous round ended, so
 * rounds never overlap. Absent when {@code txagg.ingestion.scheduler.enabled=false}.
 */
public class PollScheduler {

    private final PollRegisteredCustomers poll;

    public PollScheduler(PollRegisteredCustomers poll) {
        this.poll = Objects.requireNonNull(poll, "poll");
    }

    @Scheduled(fixedDelayString = "${txagg.ingestion.poll-interval}")
    public void pollRegisteredCustomers() {
        poll.poll();
    }
}
