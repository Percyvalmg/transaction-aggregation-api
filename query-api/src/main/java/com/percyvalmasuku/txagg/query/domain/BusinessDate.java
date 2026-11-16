package com.percyvalmasuku.txagg.query.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;

/**
 * The one function that computes a business date (AD-7): the calendar date of an instant in the
 * business zone ({@code txagg.business-zone}). No other code and no SQL computes one; later
 * stories read the stored column.
 */
public final class BusinessDate {

    private BusinessDate() {}

    /** {@code transactedAt} as a date in {@code zone}: 2026-11-16T23:30Z is 2026-11-17 in Johannesburg. */
    public static LocalDate of(Instant transactedAt, ZoneId zone) {
        Objects.requireNonNull(transactedAt, "transactedAt");
        Objects.requireNonNull(zone, "zone");
        return LocalDate.ofInstant(transactedAt, zone);
    }
}
