package com.percyvalmasuku.txagg.ingestion.application;

import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/**
 * A poll round: the unit of work for every registered customer, one after the other, for one source
 * ({@link #poll(Source)}) or for every wired source ({@link #poll()}). A unit that fails or throws
 * never stops the others; a registry that cannot be read ends the round, and the next round tries
 * again. A round whose thread is interrupted, as when the scheduler stops, runs no further unit.
 * The scheduler runs one round per source on its own execution, so a hung source holds back
 * only its own round.
 *
 * <p>Each unit runs inside the {@link UnitObservation} the round was given, so a tracer can make
 * every unit (one source, one customer, one poll) a trace of its own.
 *
 * <p>Log lines carry only {@code source} and {@code customerId} (NFR5). A unit's outcome is logged
 * at INFO when it stored, rejected or failed, and at DEBUG when there was nothing new.
 */
public class PollRegisteredCustomers {

    private static final Logger log = LoggerFactory.getLogger(PollRegisteredCustomers.class);
    private static final String SOURCE = "source";

    private final IngestionStore store;
    private final FetchSourceForCustomer unit;
    private final List<Source> sources;
    private final UnitObservation observation;

    /**
     * @param sources the sources the unit has an adapter for, in the order they are polled
     */
    public PollRegisteredCustomers(IngestionStore store, FetchSourceForCustomer unit, Collection<Source> sources) {
        this(store, unit, sources, UnitObservation.NONE);
    }

    /**
     * @param sources the sources the unit has an adapter for, in the order they are polled
     * @param observation wraps each run of the unit, one source for one customer
     */
    public PollRegisteredCustomers(
            IngestionStore store,
            FetchSourceForCustomer unit,
            Collection<Source> sources,
            UnitObservation observation) {
        this.store = Objects.requireNonNull(store, "store");
        this.unit = Objects.requireNonNull(unit, "unit");
        this.sources = List.copyOf(sources);
        this.observation = Objects.requireNonNull(observation, "observation");
    }

    /** The sources the unit has an adapter for, in the order {@link #poll()} polls them. */
    public List<Source> sources() {
        return sources;
    }

    /** Runs one round over every wired source and returns its totals. */
    public Round poll() {
        List<UUID> customers = registeredCustomers();
        Round round = Round.NONE;
        for (UUID customerId : customers) {
            if (Thread.currentThread().isInterrupted()) {
                break;
            }
            for (Source source : sources) {
                round = round.plus(runOne(source, customerId));
            }
        }
        logRound(null, round);
        return round;
    }

    /** Runs one round over {@code source} only and returns its totals. */
    public Round poll(Source source) {
        Objects.requireNonNull(source, SOURCE);
        Round round = Round.NONE;
        for (UUID customerId : registeredCustomers()) {
            if (Thread.currentThread().isInterrupted()) {
                break;
            }
            round = round.plus(runOne(source, customerId));
        }
        logRound(source, round);
        return round;
    }

    /** The registered customers; none when the registry cannot be read, which ends the round. */
    private List<UUID> registeredCustomers() {
        try {
            return store.registeredCustomers();
        } catch (RuntimeException e) {
            log.atWarn().log("Could not read the customer registry ({}); this poll round ends",
                    e.getClass().getSimpleName());
            return List.of();
        }
    }

    private static void logRound(Source source, Round round) {
        log.atDebug()
                .addKeyValue(SOURCE, source == null ? "ALL" : source)
                .log("Poll round ended: units={} succeeded={} failed={} notClaimed={} stored={} rejected={}",
                        round.units(), round.succeeded(), round.failed(), round.notClaimed(),
                        round.stored(), round.rejected());
    }

    private UnitOutcome runOne(Source source, UUID customerId) {
        UnitOutcome outcome;
        try {
            outcome = observation.observe(source, customerId, () -> unit.run(source, customerId));
        } catch (RuntimeException e) {
            log.atWarn()
                    .addKeyValue(SOURCE, source)
                    .addKeyValue("customerId", customerId)
                    .log("Ingestion unit threw ({}); the other units go on", e.getClass().getSimpleName());
            return new UnitOutcome(UnitOutcome.Status.FAILED, 0, 0, 0, 0);
        }
        boolean worthTelling = outcome.status() == UnitOutcome.Status.FAILED
                || outcome.stored() > 0
                || outcome.rejected() > 0;
        log.atLevel(worthTelling ? Level.INFO : Level.DEBUG)
                .addKeyValue(SOURCE, source)
                .addKeyValue("customerId", customerId)
                .log("Ingestion unit {}: stored={} duplicates={} rejected={} pages={}",
                        outcome.status(), outcome.stored(), outcome.duplicates(), outcome.rejected(),
                        outcome.pages());
        return outcome;
    }

    /** Totals of one round. */
    public record Round(int units, int succeeded, int failed, int notClaimed, int stored, int rejected) {

        static final Round NONE = new Round(0, 0, 0, 0, 0, 0);

        Round plus(UnitOutcome outcome) {
            return new Round(
                    units + 1,
                    succeeded + (outcome.status() == UnitOutcome.Status.SUCCEEDED ? 1 : 0),
                    failed + (outcome.status() == UnitOutcome.Status.FAILED ? 1 : 0),
                    notClaimed + (outcome.status() == UnitOutcome.Status.NOT_CLAIMED ? 1 : 0),
                    stored + outcome.stored(),
                    rejected + outcome.rejected());
        }
    }
}
