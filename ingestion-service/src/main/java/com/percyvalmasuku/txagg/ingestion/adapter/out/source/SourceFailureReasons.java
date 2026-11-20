package com.percyvalmasuku.txagg.ingestion.adapter.out.source;

import com.percyvalmasuku.txagg.ingestion.application.FailureReasons;
import com.percyvalmasuku.txagg.ingestion.domain.SyncFailureReason;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;

/**
 * Names why a unit failed, from what the source adapters throw: {@code REJECTED} when the source's
 * circuit breaker or bulkhead refused the call, {@code TIMEOUT} when the source did not connect or
 * answer in time, {@code SOURCE_UNAVAILABLE} for anything else. The cause chain is searched, a
 * refusal first.
 */
public class SourceFailureReasons implements FailureReasons {

    private static final int MAX_CAUSE_DEPTH = 16;

    @Override
    public SyncFailureReason reasonOf(Throwable failure) {
        return classify(failure);
    }

    /** As {@link #reasonOf}, for callers that are not wired with this bean. */
    public static SyncFailureReason classify(Throwable failure) {
        boolean timedOut = false;
        Throwable t = failure;
        // Bounded, so a cyclic cause chain cannot loop for ever.
        for (int depth = 0; t != null && depth < MAX_CAUSE_DEPTH; depth++, t = t.getCause()) {
            if (t instanceof CallNotPermittedException || t instanceof BulkheadFullException) {
                return SyncFailureReason.REJECTED;
            }
            timedOut |= t instanceof SourceTimeoutException;
        }
        return timedOut ? SyncFailureReason.TIMEOUT : SyncFailureReason.SOURCE_UNAVAILABLE;
    }
}
