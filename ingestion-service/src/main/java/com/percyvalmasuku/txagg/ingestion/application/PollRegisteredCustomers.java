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
 * One poll round: the unit of work for every registered customer and every wired source, one after
 * the other. A unit that fails or throws never stops the others; a registry that cannot be read
 * ends the round, and the next round tries again.
 *
 * <p>Log lines carry only {@code source} and {@code customerId} (NFR5). A unit's outcome is logged
 * at INFO when it stored, rejected or failed, and at DEBUG when there was nothing new.
 */
public class PollRegisteredCustomers {

    private static final Logger log = LoggerFactory.getLogger(PollRegisteredCustomers.class);

    private final IngestionStore store;
    private final FetchSourceForCustomer unit;
    private final List<Source> sources;

    /**
     * @param sources the sources the unit has an adapter for, in the order they are polled
     */
    public PollRegisteredCustomers(IngestionStore store, FetchSourceForCustomer unit, Collection<Source> sources) {
        this.store = Objects.requireNonNull(store, "store");
        this.unit = Objects.requireNonNull(unit, "unit");
        this.sources = List.copyOf(sources);
    }

    /** Runs one round and returns its totals. */
    public Round poll() {
        List<UUID> customers;
        try {
            customers = store.registeredCustomers();
        } catch (RuntimeException e) {
            log.atWarn().log("Could not read the customer registry ({}); this poll round ends",
                    e.getClass().getSimpleName());
            return Round.NONE;
        }
        Round round = Round.NONE;
        for (UUID customerId : customers) {
            for (Source source : sources) {
                round = round.plus(runOne(source, customerId));
            }
        }
        log.atDebug().log("Poll round ended: units={} succeeded={} failed={} notClaimed={} stored={} rejected={}",
                        round.units(), round.succeeded(), round.failed(), round.notClaimed(),
                        round.stored(), round.rejected());
        return round;
    }

    private UnitOutcome runOne(Source source, UUID customerId) {
        UnitOutcome outcome;
        try {
            outcome = unit.run(source, customerId);
        } catch (RuntimeException e) {
            log.atWarn()
                    .addKeyValue("source", source)
                    .addKeyValue("customerId", customerId)
                    .log("Ingestion unit threw ({}); the other units go on", e.getClass().getSimpleName());
            return new UnitOutcome(UnitOutcome.Status.FAILED, 0, 0, 0, 0);
        }
        boolean worthTelling = outcome.status() == UnitOutcome.Status.FAILED
                || outcome.stored() > 0
                || outcome.rejected() > 0;
        log.atLevel(worthTelling ? Level.INFO : Level.DEBUG)
                .addKeyValue("source", source)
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
