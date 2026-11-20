package com.percyvalmasuku.txagg.query.domain;

import java.time.LocalDate;
import java.util.Objects;

/**
 * One period of an aggregate series, both dates inclusive. A period cut by its range carries the
 * dates it actually covers.
 */
public record Period(LocalDate start, LocalDate end) {

    public Period {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("a period ends on or after its start");
        }
    }

    public boolean contains(LocalDate date) {
        return !date.isBefore(start) && !date.isAfter(end);
    }
}
