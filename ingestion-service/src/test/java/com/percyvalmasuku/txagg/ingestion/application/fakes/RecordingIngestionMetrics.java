package com.percyvalmasuku.txagg.ingestion.application.fakes;

import com.percyvalmasuku.txagg.ingestion.application.IngestionMetrics;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.util.ArrayList;
import java.util.List;

/** {@link IngestionMetrics} that records every call, in order, for unit tests of the use case. */
public final class RecordingIngestionMetrics implements IngestionMetrics {

    /** One call to the port. */
    public sealed interface Call {}

    public record PageCommitted(Source source, int ingested, int rejected) implements Call {}

    public record UnitSucceeded(Source source) implements Call {}

    public record UnitFailed(Source source, Class<? extends RuntimeException> cause) implements Call {}

    private final List<Call> calls = new ArrayList<>();

    @Override
    public synchronized void pageCommitted(Source source, int ingested, int rejected) {
        calls.add(new PageCommitted(source, ingested, rejected));
    }

    @Override
    public synchronized void unitSucceeded(Source source) {
        calls.add(new UnitSucceeded(source));
    }

    @Override
    public synchronized void unitFailed(Source source, RuntimeException cause) {
        calls.add(new UnitFailed(source, cause.getClass()));
    }

    public synchronized List<Call> calls() {
        return List.copyOf(calls);
    }
}
