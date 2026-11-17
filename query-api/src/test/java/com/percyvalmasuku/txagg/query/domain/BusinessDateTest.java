package com.percyvalmasuku.txagg.query.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

class BusinessDateTest {

    private static final ZoneId JOHANNESBURG = ZoneId.of("Africa/Johannesburg");

    @Test
    void lateEveningUtcIsTheNextDayInJohannesburg() {
        // 23:30 UTC is 01:30 the next morning in Johannesburg (UTC+2, no daylight saving).
        assertThat(BusinessDate.of(Instant.parse("2026-11-16T23:30:00Z"), JOHANNESBURG))
                .isEqualTo(LocalDate.parse("2026-11-17"));
    }

    @ParameterizedTest
    @CsvSource({
        "2026-11-16T21:59:59.999Z, 2026-11-16",
        "2026-11-16T22:00:00Z,     2026-11-17",
        "2026-06-30T22:00:00Z,     2026-07-01",
        "2026-12-31T21:59:59Z,     2026-12-31",
        "2026-12-31T22:00:00Z,     2027-01-01"
    })
    void johannesburgHasNoDaylightSavingAllYear(String instant, String date) {
        assertThat(BusinessDate.of(Instant.parse(instant), JOHANNESBURG)).isEqualTo(LocalDate.parse(date));
    }

    @ParameterizedTest
    @CsvSource({
        "UTC,              2026-11-16T23:30:00Z, 2026-11-16",
        "America/New_York, 2026-11-17T03:30:00Z, 2026-11-16",
        "Asia/Tokyo,       2026-11-16T15:30:00Z, 2026-11-17"
    })
    void anotherZoneGivesItsOwnCalendarDate(String zone, String instant, String date) {
        assertThat(BusinessDate.of(Instant.parse(instant), ZoneId.of(zone))).isEqualTo(LocalDate.parse(date));
    }

    @Test
    void nullsAreRefused() {
        Instant instant = Instant.parse("2026-11-16T23:30:00Z");
        assertThatThrownBy(() -> BusinessDate.of(null, JOHANNESBURG)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> BusinessDate.of(instant, null)).isInstanceOf(NullPointerException.class);
    }
}
