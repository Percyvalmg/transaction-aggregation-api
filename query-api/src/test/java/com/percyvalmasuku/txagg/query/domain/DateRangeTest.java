package com.percyvalmasuku.txagg.query.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DateRangeTest {

    private static DateRange range(String from, String to) {
        return new DateRange(LocalDate.parse(from), LocalDate.parse(to));
    }

    private static Period period(String start, String end) {
        return new Period(LocalDate.parse(start), LocalDate.parse(end));
    }

    @ParameterizedTest
    @CsvSource({
        "2026-11-17, 2026-11-17", // a single day
        "2026-01-01, 2027-01-01", // 366 days counted inclusively
        "2028-01-01, 2028-12-31" // a leap year
    })
    void acceptsOneDayUpToThreeHundredAndSixtySixDays(String from, String to) {
        assertThat(range(from, to).from()).isEqualTo(LocalDate.parse(from));
    }

    @ParameterizedTest
    @CsvSource({
        "2026-11-18, 2026-11-17", // from after to
        "2026-01-01, 2027-01-02" // 367 days
    })
    void refusesFromAfterToOrMoreThanThreeHundredAndSixtySixDays(String from, String to) {
        assertThatThrownBy(() -> range(from, to)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void dailyPeriodsAreEachDayOfTheRange() {
        assertThat(range("2026-11-29", "2026-12-01").periods(Granularity.DAY)).containsExactly(
                period("2026-11-29", "2026-11-29"),
                period("2026-11-30", "2026-11-30"),
                period("2026-12-01", "2026-12-01"));
    }

    @Test
    void weeksRunMondayToSundayAndTheFirstAndLastAreCutByTheRange() {
        // Wednesday 2026-11-04 to Tuesday 2026-11-17.
        assertThat(range("2026-11-04", "2026-11-17").periods(Granularity.WEEK)).containsExactly(
                period("2026-11-04", "2026-11-08"),
                period("2026-11-09", "2026-11-15"),
                period("2026-11-16", "2026-11-17"));
    }

    @Test
    void theWeekAcrossTheEndOfAYearIsOnePeriodAndNoDayIsMissedOrRepeated() {
        List<Period> weeks = range("2026-12-21", "2027-01-10").periods(Granularity.WEEK);

        assertThat(weeks)
                .containsExactly(
                        period("2026-12-21", "2026-12-27"),
                        period("2026-12-28", "2027-01-03"),
                        period("2027-01-04", "2027-01-10"))
                .extracting(week -> week.start().getDayOfWeek())
                .containsOnly(DayOfWeek.MONDAY);
    }

    @Test
    void monthsAreCalendarMonthsCutByTheRange() {
        assertThat(range("2026-01-15", "2026-03-10").periods(Granularity.MONTH)).containsExactly(
                period("2026-01-15", "2026-01-31"),
                period("2026-02-01", "2026-02-28"),
                period("2026-03-01", "2026-03-10"));
    }

    @Test
    void aSingleDayIsOnePeriodAtAnyGranularity() {
        for (Granularity granularity : Granularity.values()) {
            assertThat(range("2026-11-17", "2026-11-17").periods(granularity))
                    .containsExactly(period("2026-11-17", "2026-11-17"));
        }
    }

    @Test
    void theLongestRangeOfDaysHasThreeHundredAndSixtySixPeriodsWithoutGaps() {
        List<Period> days = range("2026-01-01", "2027-01-01").periods(Granularity.DAY);

        assertThat(days).hasSize(DateRange.MAX_DAYS);
        for (int i = 1; i < days.size(); i++) {
            assertThat(days.get(i).start()).isEqualTo(days.get(i - 1).end().plusDays(1));
        }
    }

    @Test
    void aPeriodEndsOnOrAfterItsStart() {
        LocalDate day = LocalDate.parse("2026-11-17");
        LocalDate dayBefore = day.minusDays(1);

        assertThatThrownBy(() -> new Period(day, dayBefore)).isInstanceOf(IllegalArgumentException.class);
    }
}
