package com.percyvalmasuku.txagg.query.archfixture.adapter.out.persistence;

import com.percyvalmasuku.txagg.query.archfixture.application.ReadModelStore;

/** Exempt: the implementor of the store may call its own write methods. */
public class SomeReadModelStore implements ReadModelStore {

    @Override
    public Object lock(Object id) {
        return null;
    }

    @Override
    public boolean insert(Object row) {
        return true;
    }

    @Override
    public void update(Object row) {
        if (!insert(row)) {
            throw new IllegalStateException();
        }
    }
}
