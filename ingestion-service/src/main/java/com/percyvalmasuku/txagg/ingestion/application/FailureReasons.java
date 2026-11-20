package com.percyvalmasuku.txagg.ingestion.application;

import com.percyvalmasuku.txagg.ingestion.domain.SyncFailureReason;

/**
 * The port that names why a unit failed. Only the source adapters know what a refusal or a timeout
 * looks like, so they decide.
 */
public interface FailureReasons {

    /** The reason of {@code failure}, looked for anywhere in its cause chain. */
    SyncFailureReason reasonOf(Throwable failure);
}
