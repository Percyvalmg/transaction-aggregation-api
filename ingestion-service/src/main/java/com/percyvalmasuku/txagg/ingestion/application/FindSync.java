package com.percyvalmasuku.txagg.ingestion.application;

import com.percyvalmasuku.txagg.ingestion.domain.Sync;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** A customer reads one of their own syncs (FR10); another customer's sync is not found (FR32). */
public class FindSync {

    private final SyncStore store;

    public FindSync(SyncStore store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    /** The sync {@code syncId} when it is {@code customerId}'s; empty otherwise. */
    public Optional<Sync> find(UUID syncId, UUID customerId) {
        return store.find(Objects.requireNonNull(syncId, "syncId"), Objects.requireNonNull(customerId, "customerId"));
    }
}
