package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

/** Waiting on the running stack: a condition polled until it holds or a deadline passes. */
final class Await {

    private static final Duration PAUSE = Duration.ofSeconds(2);

    private Await() {}

    /** The pause between two probes of the running stack. */
    static void pause() {
        LockSupport.parkNanos(PAUSE.toNanos());
    }

    /**
     * Polls {@code condition} until it holds or {@code timeout} passes, then asserts it. A probe that
     * fails on its own, such as a passing error of the metrics backend or of a service that is
     * starting, is tried again until the deadline; the last such failure is reported.
     */
    static void until(String description, Duration timeout, BooleanSupplier condition) {
        Instant deadline = Instant.now().plus(timeout);
        RuntimeException lastError = null;
        AssertionError lastFailure = null;
        while (Instant.now().isBefore(deadline)) {
            try {
                if (condition.getAsBoolean()) {
                    return;
                }
                lastFailure = null;
                lastError = null;
            } catch (AssertionError e) {
                lastFailure = e;
            } catch (RuntimeException e) {
                lastError = e;
            }
            LockSupport.parkNanos(PAUSE.toNanos());
        }
        Throwable last = lastFailure != null ? lastFailure : lastError;
        if (last != null) {
            throw new AssertionError(description + " within " + timeout + ": the last probe failed", last);
        }
        assertThat(condition.getAsBoolean()).as("%s within %s", description, timeout).isTrue();
    }
}
