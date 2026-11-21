package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.domain.DateRange;
import com.percyvalmasuku.txagg.query.domain.Granularity;
import java.time.LocalDate;
import java.util.Locale;

/**
 * The query parameters every aggregate endpoint shares (Epic 4): {@code from} and {@code to}, ISO
 * business dates, inclusive, at most {@value DateRange#MAX_DAYS} days apart counted inclusively, and,
 * for a series, {@code granularity}. A value out of bounds is {@link InvalidParameterException}.
 */
final class AggregateParameters {

    static final String FROM = "from";
    static final String TO = "to";
    static final String GRANULARITY = "granularity";

    /** The descriptions of {@code from} and {@code to}, the same on every aggregate endpoint. */
    static final String FROM_DESCRIPTION = "First business date, inclusive (ISO date).";
    static final String TO_DESCRIPTION = "Last business date, inclusive (ISO date); not before from, and at most "
            + DateRange.MAX_DAYS + " days counted inclusively.";
    static final String GRANULARITY_DESCRIPTION =
            "Period length: a day, an ISO week (Monday to Sunday) or a calendar month.";

    private AggregateParameters() {}

    /** A business date is a four-digit year: wider ISO years parse but PostgreSQL cannot hold them all. */
    private static final int FIRST_YEAR = 1;
    private static final int LAST_YEAR = 9999;

    static DateRange range(LocalDate from, LocalDate to) {
        if (outsideYears(from)) {
            throw new InvalidParameterException(FROM);
        }
        if (outsideYears(to)) {
            throw new InvalidParameterException(TO);
        }
        try {
            return new DateRange(from, to);
        } catch (IllegalArgumentException _) {
            throw new InvalidParameterException(TO);
        }
    }

    private static boolean outsideYears(LocalDate date) {
        return date.getYear() < FIRST_YEAR || date.getYear() > LAST_YEAR;
    }

    /** {@code day}, {@code week} or {@code month}, in lower case. */
    static Granularity granularityOf(String value) {
        for (Granularity granularity : Granularity.values()) {
            if (granularity.name().toLowerCase(Locale.ROOT).equals(value)) {
                return granularity;
            }
        }
        throw new InvalidParameterException(GRANULARITY);
    }
}
