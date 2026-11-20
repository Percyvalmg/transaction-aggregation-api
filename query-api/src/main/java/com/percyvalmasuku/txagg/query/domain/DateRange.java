package com.percyvalmasuku.txagg.query.domain;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The business dates an aggregate covers, {@code from} to {@code to}, both inclusive: at least one
 * day and at most {@link #MAX_DAYS}.
 */
public record DateRange(LocalDate from, LocalDate to) {

    /** The longest range, its days counted inclusively: a leap year, or 2026-01-01 to 2027-01-01. */
    public static final int MAX_DAYS = 366;

    /** @throws IllegalArgumentException when {@code from} is after {@code to} or the range is too long */
    public DateRange {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("from must not be after to");
        }
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_DAYS) {
            throw new IllegalArgumentException("a range spans at most " + MAX_DAYS + " days");
        }
    }

    /**
     * Every period of {@code granularity} that meets the range, in order and without gaps; the first
     * and last are cut to the range when it starts or ends inside them.
     */
    public List<Period> periods(Granularity granularity) {
        Objects.requireNonNull(granularity, "granularity");
        List<Period> periods = new ArrayList<>();
        LocalDate start = from;
        while (!start.isAfter(to)) {
            LocalDate end = granularity.endOf(start);
            if (end.isAfter(to)) {
                end = to;
            }
            periods.add(new Period(start, end));
            start = end.plusDays(1);
        }
        return periods;
    }
}
