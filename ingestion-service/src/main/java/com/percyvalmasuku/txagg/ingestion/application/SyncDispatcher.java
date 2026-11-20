package com.percyvalmasuku.txagg.ingestion.application;

import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.util.UUID;

/**
 * Starts one source of a sync on an execution of its own and returns at once, so a hung source
 * delays neither the request nor the other sources. The execution runs {@link RunSyncSource}.
 */
public interface SyncDispatcher {

    /**
     * @throws RuntimeException when the source cannot be started, as when the service is stopping
     */
    void dispatch(UUID syncId, UUID customerId, Source source);
}
