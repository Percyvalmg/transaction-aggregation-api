package com.percyvalmasuku.txagg.query.archfixture.adapter.in.kafka;

import com.percyvalmasuku.txagg.query.archfixture.application.DailyRollupStore;

/** Violates the read-model write rule: a listener that adds to the rollups past the use case. */
public class ListenerWritesRollups {

    void on(DailyRollupStore rollups, Object change) {
        rollups.add(change);
    }
}
