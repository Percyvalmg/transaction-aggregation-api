package com.percyvalmasuku.txagg.query.archfixture.application;

/** Stands in for the read model's store port. */
public interface ReadModelStore {

    Object lock(Object id);

    boolean insert(Object row);

    void update(Object row);
}
