package com.percyvalmasuku.txagg.ingestion.adapter.out.metrics;

import com.percyvalmasuku.txagg.ingestion.application.IngestionMetrics;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * {@link IngestionMetrics} as Micrometer counters, exported over OTLP with the rest of the
 * service's meters:
 *
 * <ul>
 *   <li>{@value #UNITS}, tagged {@code source} and {@code outcome}: {@code success} for a unit that
 *       read its source to the end, {@code rejected} for one whose fetch the source's circuit
 *       breaker or bulkhead refused, {@code failure} for any other failed unit;
 *   <li>{@value #RECORDS_INGESTED}, tagged {@code source}: rows newly stored by committed pages;
 *   <li>{@value #RECORDS_REJECTED}, tagged {@code source}: records of committed pages skipped by
 *       normalisation.
 * </ul>
 *
 * <p>Every counter is registered at zero for every source when the adapter is built, so each
 * series exists before its first increment. No other tag is ever added: never a customer id, a
 * description or a card reference (NFR5).
 */
public class MicrometerIngestionMetrics implements IngestionMetrics {

    public static final String UNITS = "txagg.ingestion.units";
    public static final String RECORDS_INGESTED = "txagg.ingestion.records.ingested";
    public static final String RECORDS_REJECTED = "txagg.ingestion.records.rejected";
    public static final String SOURCE_TAG = "source";
    public static final String OUTCOME_TAG = "outcome";

    private static final int MAX_CAUSE_DEPTH = 16;

    /** The values of the {@code outcome} tag. */
    public enum Outcome {
        SUCCESS,
        FAILURE,
        REJECTED;

        public String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final Map<Source, Map<Outcome, Counter>> unitCounters = new EnumMap<>(Source.class);
    private final Map<Source, Counter> ingested = new EnumMap<>(Source.class);
    private final Map<Source, Counter> rejected = new EnumMap<>(Source.class);

    public MicrometerIngestionMetrics(MeterRegistry registry) {
        Objects.requireNonNull(registry, "registry");
        for (Source source : Source.values()) {
            Map<Outcome, Counter> byOutcome = new EnumMap<>(Outcome.class);
            for (Outcome outcome : Outcome.values()) {
                byOutcome.put(outcome, Counter.builder(UNITS)
                        .description("Ingestion units of work that ended, by source and outcome")
                        .tag(SOURCE_TAG, source.name())
                        .tag(OUTCOME_TAG, outcome.tag())
                        .register(registry));
            }
            unitCounters.put(source, byOutcome);
            ingested.put(source, Counter.builder(RECORDS_INGESTED)
                    .description("Transactions newly stored by committed pages, by source")
                    .tag(SOURCE_TAG, source.name())
                    .register(registry));
            rejected.put(source, Counter.builder(RECORDS_REJECTED)
                    .description("Source records of committed pages skipped because they could not be normalised, by source")
                    .tag(SOURCE_TAG, source.name())
                    .register(registry));
        }
    }

    @Override
    public void pageCommitted(Source source, int ingestedRecords, int rejectedRecords) {
        if (ingestedRecords > 0) {
            ingested.get(source).increment(ingestedRecords);
        }
        if (rejectedRecords > 0) {
            rejected.get(source).increment(rejectedRecords);
        }
    }

    @Override
    public void unitSucceeded(Source source) {
        unitCounters.get(source).get(Outcome.SUCCESS).increment();
    }

    @Override
    public void unitFailed(Source source, RuntimeException cause) {
        unitCounters.get(source).get(outcomeOf(cause)).increment();
    }

    /**
     * {@code rejected} when the call was refused by the source's breaker or bulkhead, anywhere in
     * the cause chain; {@code failure} otherwise.
     */
    static Outcome outcomeOf(Throwable cause) {
        Throwable t = cause;
        // Bounded, so a cyclic cause chain cannot loop for ever.
        for (int depth = 0; t != null && depth < MAX_CAUSE_DEPTH; depth++, t = t.getCause()) {
            if (t instanceof CallNotPermittedException || t instanceof BulkheadFullException) {
                return Outcome.REJECTED;
            }
        }
        return Outcome.FAILURE;
    }
}
