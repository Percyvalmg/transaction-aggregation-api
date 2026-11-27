package com.percyvalmasuku.txagg.ingestion.adapter.in.scheduler;

import com.percyvalmasuku.txagg.ingestion.application.PollRegisteredCustomers;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * Polls each wired source on its own execution: one thread per source, each running that source's
 * round {@code txagg.ingestion.poll-interval} after its previous round ended. A source's rounds
 * never overlap, and a hung or slow source can neither delay nor skip another source's rounds.
 * Absent when {@code txagg.ingestion.scheduler.enabled=false}.
 *
 * <p>The threads belong to a scheduler of its own, not a context bean, so Spring Boot's scheduler
 * stays with the outbox relay and the pool needs no resizing when sources are added. A round is not
 * observed as a whole: each of its units is a trace of its own (see {@link PollUnitObservation}).
 *
 * <p>Started last and stopped first with the context. Stopping interrupts the rounds in progress
 * and waits at most {@link #STOP_TIMEOUT} for them to end.
 */
public class PollScheduler implements SmartLifecycle {

    /** Longest wait, on stop, for interrupted rounds to end. */
    static final Duration STOP_TIMEOUT = Duration.ofSeconds(5);

    private final PollRegisteredCustomers poll;
    private final Duration interval;
    private ThreadPoolTaskScheduler scheduler;

    public PollScheduler(PollRegisteredCustomers poll, Duration interval) {
        this.poll = Objects.requireNonNull(poll, "poll");
        this.interval = Objects.requireNonNull(interval, "interval");
        if (interval.isNegative() || interval.isZero()) {
            throw new IllegalArgumentException("the poll interval must be positive");
        }
    }

    @Override
    public synchronized void start() {
        if (scheduler != null) {
            return;
        }
        List<Source> sources = poll.sources();
        ThreadPoolTaskScheduler threads = new ThreadPoolTaskScheduler();
        threads.setPoolSize(Math.max(1, sources.size()));
        threads.setThreadNamePrefix("ingestion-poll-");
        threads.setWaitForTasksToCompleteOnShutdown(false);
        threads.setAwaitTerminationMillis(STOP_TIMEOUT.toMillis());
        threads.initialize();
        for (Source source : sources) {
            threads.scheduleWithFixedDelay(() -> runRound(source), interval);
        }
        scheduler = threads;
    }

    private void runRound(Source source) {
        poll.poll(source);
    }

    /** Interrupts the rounds in progress and waits at most {@link #STOP_TIMEOUT} for them to end. */
    @Override
    public synchronized void stop() {
        if (scheduler == null) {
            return;
        }
        scheduler.shutdown();
        scheduler = null;
    }

    @Override
    public synchronized boolean isRunning() {
        return scheduler != null;
    }
}
