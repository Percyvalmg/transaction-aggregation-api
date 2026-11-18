package com.percyvalmasuku.txagg.ingestion.application;

import com.percyvalmasuku.txagg.ingestion.domain.Source;

/**
 * The port through which the unit of work reports its outcomes, per source, to whoever measures
 * them. Only the source is passed: never a customer id or any record's data (NFR5).
 *
 * <p>A unit skipped because another holder has the lease reports nothing; a claim that throws is a
 * failure.
 */
public interface IngestionMetrics {

    /** A page was committed: {@code ingested} rows newly stored, {@code rejected} records skipped by normalisation. */
    void pageCommitted(Source source, int ingested, int rejected);

    /** A claimed unit read its source to the end. */
    void unitSucceeded(Source source);

    /**
     * A unit failed: its claim, a fetch or a store threw {@code cause}. The implementation decides
     * whether {@code cause} is a refusal of the call (a rejection) rather than a failure.
     */
    void unitFailed(Source source, RuntimeException cause);
}
