package com.percyvalmasuku.txagg.query.adapter.in.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class PageCursorTest {

    private static final String FILTERS = "0123456789abcdef";
    private static final String OTHER_FILTERS = "fedcba9876543210";

    @ParameterizedTest
    @ValueSource(strings = {"2026-11-16T23:30:00Z", "2026-11-16T23:30:00.123456Z", "2026-11-16T23:30:00.000001Z"})
    void roundTripsToTheMicrosecond(String instant) {
        PageCursor cursor = new PageCursor(Instant.parse(instant), UUID.randomUUID(), FILTERS);

        assertThat(PageCursor.decode(cursor.encode(), FILTERS)).isEqualTo(cursor);
    }

    @Test
    void isOpaqueUrlSafeText() {
        String encoded = new PageCursor(Instant.parse("2026-11-16T23:30:00.123456Z"), UUID.randomUUID(), FILTERS)
                .encode();

        assertThat(encoded).matches("[A-Za-z0-9_-]+");
    }

    @Test
    void refusesACursorWrittenUnderOtherFilters() {
        String encoded = new PageCursor(Instant.parse("2026-11-16T23:30:00Z"), UUID.randomUUID(), FILTERS).encode();

        assertThatThrownBy(() -> PageCursor.decode(encoded, OTHER_FILTERS))
                .isInstanceOf(InvalidParameterException.class)
                .extracting(ex -> ((InvalidParameterException) ex).parameter())
                .isEqualTo("cursor");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "0123456789ABCDEF", "0123456789abcde", "0123456789abcdef0", "x"})
    void holdsOnlyAFingerprintOfSixteenLowerCaseHexDigits(String filters) {
        Instant at = Instant.parse("2026-11-16T23:30:00Z");
        UUID id = UUID.randomUUID();

        assertThatThrownBy(() -> new PageCursor(at, id, filters)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"%%%", "not base64!", "anVuaw"})
    void refusesWhatIsNotACursor(String cursor) {
        assertThatThrownBy(() -> PageCursor.decode(cursor, FILTERS))
                .isInstanceOf(InvalidParameterException.class)
                .hasMessage("invalid query parameter: cursor");
    }

    @Test
    void refusesAnOverlongValueBeforeDecoding() {
        String overlong = "A".repeat(200);
        assertThatThrownBy(() -> PageCursor.decode(overlong, FILTERS)).isInstanceOf(InvalidParameterException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "junk", "junk|junk", "2026-11-16T23:30:00Z", "2026-11-16T23:30:00Z|", "2026-11-16T23:30:00Z|1-1-1-1-1",
        "yesterday|6c688ae1-6791-470c-a79a-239229365de3|0123456789abcdef",
        "2026-11-16T23:30:00Z|1-1-1-1-1|0123456789abcdef",
        // A cursor of before the filters: no fingerprint.
        "2026-11-16T23:30:00Z|6c688ae1-6791-470c-a79a-239229365de3",
        "2026-11-16T23:30:00Z|6c688ae1-6791-470c-a79a-239229365de3|x",
        "2026-11-16T23:30:00Z|6c688ae1-6791-470c-a79a-239229365de3|0123456789abcdef|",
        // Instants Java reads but the read model cannot hold.
        "+300000-01-01T00:00:00Z|6c688ae1-6791-470c-a79a-239229365de3|0123456789abcdef",
        "-5000-01-01T00:00:00Z|6c688ae1-6791-470c-a79a-239229365de3|0123456789abcdef"
    })
    void refusesValidBase64OfJunk(String plain) {
        String cursor = Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> PageCursor.decode(cursor, FILTERS)).isInstanceOf(InvalidParameterException.class);
    }
}
