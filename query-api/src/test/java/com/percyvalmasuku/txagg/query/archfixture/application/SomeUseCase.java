package com.percyvalmasuku.txagg.query.archfixture.application;

/** Allowed: the use case writes the read model. */
public class SomeUseCase {

    void apply(ReadModelStore store, Object row) {
        store.lock(row);
        store.insert(row);
        store.update(row);
    }
}
