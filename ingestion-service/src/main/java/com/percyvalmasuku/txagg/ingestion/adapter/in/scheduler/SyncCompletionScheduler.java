package com.percyvalmasuku.txagg.ingestion.adapter.in.scheduler;

import com.percyvalmasuku.txagg.ingestion.application.CompleteSyncs;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Ends the syncs that can end every {@code txagg.sync.completion-check-interval} after the previous
 * check ended. A failed check is logged by failure type only; the next one tries again.
 */
public class SyncCompletionScheduler {

    private static final Logger log = LoggerFactory.getLogger(SyncCompletionScheduler.class);

    private final CompleteSyncs completeSyncs;

    public SyncCompletionScheduler(CompleteSyncs completeSyncs) {
        this.completeSyncs = Objects.requireNonNull(completeSyncs, "completeSyncs");
    }

    @Scheduled(fixedDelayString = "${txagg.sync.completion-check-interval}")
    public void completeEnded() {
        try {
            completeSyncs.completeEnded();
        } catch (RuntimeException e) {
            log.atWarn().log("Sync completion check failed ({}); the next check tries again",
                    e.getClass().getSimpleName());
        }
    }
}
