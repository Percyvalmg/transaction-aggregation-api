package com.percyvalmasuku.txagg.query.archfixture.adapter.in.kafka;

import com.percyvalmasuku.txagg.query.archfixture.application.ReadModelStore;

/** Not a write: locking reads the row. */
public class ListenerLocksReadModel {

    Object on(ReadModelStore store, Object id) {
        return store.lock(id);
    }
}
