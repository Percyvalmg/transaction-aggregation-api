package com.percyvalmasuku.txagg.query.archfixture.adapter.in.kafka;

import com.percyvalmasuku.txagg.query.archfixture.application.ReadModelStore;

/** Violates the read-model write rule: a listener that writes past the use case. */
public class ListenerWritesReadModel {

    void on(ReadModelStore store, Object row) {
        if (!store.insert(row)) {
            store.update(row);
        }
    }
}
