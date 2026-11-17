package com.percyvalmasuku.txagg.mocks.admin;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * A source the mock implements: it can append new synthetic records for a demo customer and name
 * the customers it holds records for.
 */
public interface SourceEmitter {

    Source source();

    /**
     * Appends {@code count} new records for the customer at the end of this source's arrival
     * order.
     *
     * @param customerId a demo customer
     * @param count number of records, at least 1
     * @param transactedAt the transaction time of every new record; a past time stands for a late
     *     arrival
     * @return the transaction ids of the new records, in arrival order
     */
    List<String> emit(UUID customerId, int count, Instant transactedAt);

    /** The customers this source holds at least one record for. */
    Set<UUID> customers();
}
