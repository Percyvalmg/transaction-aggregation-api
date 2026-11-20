package com.percyvalmasuku.txagg.query.archfixture.application;

/** Stands in for the daily rollups' store port. */
public interface DailyRollupStore {

    void add(Object change);
}
