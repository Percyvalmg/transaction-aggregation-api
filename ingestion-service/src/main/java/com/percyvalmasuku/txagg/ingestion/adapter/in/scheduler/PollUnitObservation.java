package com.percyvalmasuku.txagg.ingestion.adapter.in.scheduler;

import com.percyvalmasuku.txagg.ingestion.application.UnitObservation;
import com.percyvalmasuku.txagg.ingestion.application.UnitOutcome;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.opentelemetry.context.Context;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Each unit of a poll round (one source, one customer, one poll) as a {@value #OBSERVATION}
 * observation of its own, with no parent: its span is the root of the unit's trace, and the source
 * fetches and the stores of its pages are its children. Each outbox row the unit writes names the
 * store span in its {@code traceparent}, so every transaction the unit stores is followed in that
 * trace, even when an observation or a span is current on the polling thread (such as Spring's
 * {@code @Scheduled} observation). The span carries only {@code source} and {@code customerId} (AD-14).
 */
public class PollUnitObservation implements UnitObservation {

    public static final String OBSERVATION = "txagg.ingestion.unit";

    private final ObservationRegistry observations;

    public PollUnitObservation(ObservationRegistry observations) {
        this.observations = Objects.requireNonNull(observations, "observations");
    }

    @Override
    public UnitOutcome observe(Source source, UUID customerId, Supplier<UnitOutcome> unit) {
        Observation observation = Observation.createNotStarted(OBSERVATION, observations)
                .contextualName("ingest " + source.name())
                .lowCardinalityKeyValue("source", source.name())
                .highCardinalityKeyValue("customerId", customerId.toString());
        // A root: whatever is current on the polling thread is not this unit's parent, neither an
        // observation (its parent) nor a span (the tracer's parent when the observation has none).
        observation.parentObservation(null);
        try (var _ = Context.root().makeCurrent()) {
            return observation.observe(() -> {
                UnitOutcome outcome = unit.get();
                // A failed unit returns its cause rather than throwing it: report it, so the span and
                // the timer show the failure (the span keeps the exception's type only, AD-14).
                outcome.failureCause().ifPresent(observation::error);
                return outcome;
            });
        }
    }
}
