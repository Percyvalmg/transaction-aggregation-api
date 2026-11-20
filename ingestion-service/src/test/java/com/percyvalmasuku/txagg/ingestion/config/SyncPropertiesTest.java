package com.percyvalmasuku.txagg.ingestion.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.ZoneId;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class SyncPropertiesTest {

    private static final Duration SECOND = Duration.ofSeconds(1);

    @Test
    void acceptsPositiveDurations() {
        SyncProperties properties = new SyncProperties(Duration.ofSeconds(30), SECOND, SECOND);

        assertThat(properties.sourceWait()).isEqualTo(Duration.ofSeconds(30));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void refusesAMissingZeroOrNegativeDurationNamingItsProperty(int which) {
        String[] names = {"txagg.sync.source-wait", "txagg.sync.claim-retry-interval",
            "txagg.sync.completion-check-interval"};
        for (Duration bad : new Duration[] {null, Duration.ZERO, Duration.ofSeconds(-1)}) {
            Duration[] values = {SECOND, SECOND, SECOND};
            values[which] = bad;
            assertThatThrownBy(() -> new SyncProperties(values[0], values[1], values[2]))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(names[which]);
        }
    }

    @Test
    void theBusinessZoneIsRequired() {
        assertThat(new BusinessZoneProperties(ZoneId.of("Africa/Johannesburg")).businessZone())
                .isEqualTo(ZoneId.of("Africa/Johannesburg"));
        assertThatThrownBy(() -> new BusinessZoneProperties(null)).isInstanceOf(IllegalArgumentException.class);
    }
}
