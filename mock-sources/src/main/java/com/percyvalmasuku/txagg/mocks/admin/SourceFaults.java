package com.percyvalmasuku.txagg.mocks.admin;

import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.random.RandomGenerator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The faults injected into each source's data path, held in memory and starting normal. A test and
 * demonstration control over synthetic data: every source starts and resets to normal.
 *
 * <p>Thread-safe: settings are read and replaced under this object's monitor, and a hung request
 * waits on it until its source's hang is cleared or reset, or for at most {@link #HANG_CAP}.
 */
@Component
public class SourceFaults {

    /** Longest time a hung request is held before it is served. */
    static final Duration HANG_CAP = Duration.ofMinutes(5);

    /** Resolution of {@code errorRate}: draws are made in millionths. */
    private static final int DRAW_RANGE = 1_000_000;

    private final Map<Source, Settings> settings = new EnumMap<>(Source.class);
    private final RandomGenerator random;

    @Autowired
    public SourceFaults() {
        this(RandomGenerator.getDefault());
    }

    SourceFaults(RandomGenerator random) {
        this.random = Objects.requireNonNull(random, "random");
        for (Source source : Source.values()) {
            settings.put(source, Settings.NORMAL);
        }
    }

    /**
     * One source's faults.
     *
     * @param latencyMs added to every request, 0 to 60000
     * @param hang whether requests are held until the hang is cleared or reset
     * @param errorRate share of requests that fail, 0 to 1
     * @param failNext how many of the next requests fail, 0 to 1000; checked before {@code errorRate}
     */
    public record Settings(int latencyMs, boolean hang, BigDecimal errorRate, int failNext) {

        public static final Settings NORMAL = new Settings(0, false, BigDecimal.ZERO, 0);

        public Settings {
            Objects.requireNonNull(errorRate, "errorRate");
        }
    }

    public synchronized Settings get(Source source) {
        return settings.get(source);
    }

    /** Replaces the source's settings; a request held by a hang is released when the hang is cleared. */
    public synchronized void replace(Source source, Settings replacement) {
        settings.put(source, Objects.requireNonNull(replacement, "replacement"));
        notifyAll();
    }

    /** Back to normal; releases the source's hung requests. */
    public synchronized void reset(Source source) {
        replace(source, Settings.NORMAL);
    }

    /** Releases every hung request when the mock stops. */
    @PreDestroy
    public synchronized void resetAll() {
        for (Source source : Source.values()) {
            settings.put(source, Settings.NORMAL);
        }
        notifyAll();
    }

    /**
     * Applies the source's faults to one request: the added latency, then the hang, then the
     * failure decision.
     *
     * @return true when the request must fail
     */
    public boolean apply(Source source) throws InterruptedException {
        int latency = get(source).latencyMs();
        if (latency > 0) {
            Thread.sleep(latency);
        }
        awaitNoHang(source);
        return decideFailure(source);
    }

    private synchronized void awaitNoHang(Source source) throws InterruptedException {
        long deadline = System.nanoTime() + HANG_CAP.toNanos();
        while (settings.get(source).hang()) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                return;
            }
            Duration wait = Duration.ofNanos(remaining);
            wait(Math.max(1, wait.toMillis()));
        }
    }

    private synchronized boolean decideFailure(Source source) {
        Settings current = settings.get(source);
        if (current.failNext() > 0) {
            settings.put(source, new Settings(
                    current.latencyMs(), current.hang(), current.errorRate(), current.failNext() - 1));
            return true;
        }
        int millionths = current.errorRate().movePointRight(6).intValue();
        if (millionths <= 0) {
            return false;
        }
        return millionths >= DRAW_RANGE || random.nextInt(DRAW_RANGE) < millionths;
    }
}
