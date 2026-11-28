package com.percyvalmasuku.txagg.ingestion.application;

import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Wraps each run of the ingestion unit of a poll round, so that whoever measures it, such as a
 * tracer, can make the unit a unit of its own (one source, one customer, one poll). Only the source
 * and the customer id are passed: never any record's data (NFR5).
 */
@FunctionalInterface
public interface UnitObservation {

    /** Runs the unit as it is, observing nothing. */
    UnitObservation NONE = (source, customerId, unit) -> unit.get();

    /** Runs {@code unit} for {@code source} and {@code customerId} and returns its outcome. */
    UnitOutcome observe(Source source, UUID customerId, Supplier<UnitOutcome> unit);
}
