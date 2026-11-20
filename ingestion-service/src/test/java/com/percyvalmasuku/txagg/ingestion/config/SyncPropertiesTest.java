package com.percyvalmasuku.txagg.ingestion.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.ZoneId;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.io.ClassPathResource;

class SyncPropertiesTest {

    private static final Duration SECOND = Duration.ofSeconds(1);

    /** The sync settings the packaged {@code application.yaml} gives, with {@code overrides} on top. */
    private static SyncProperties packaged(Map<String, String> overrides) {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yaml"));
        Properties properties = yaml.getObject();
        assertThat(properties).isNotNull();
        properties.putAll(overrides);
        return new Binder(new MapConfigurationPropertySource(properties))
                .bind("txagg.sync", SyncProperties.class)
                .get();
    }

    @Test
    void acceptsPositiveDurationsAndAZeroCooldown() {
        SyncProperties properties = new SyncProperties(Duration.ofSeconds(30), SECOND, SECOND, Duration.ZERO);

        assertThat(properties.sourceWait()).isEqualTo(Duration.ofSeconds(30));
        assertThat(properties.cooldown()).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void refusesAMissingZeroOrNegativeDurationNamingItsProperty(int which) {
        String[] names = {"txagg.sync.source-wait", "txagg.sync.claim-retry-interval",
            "txagg.sync.completion-check-interval"};
        for (Duration bad : new Duration[] {null, Duration.ZERO, Duration.ofSeconds(-1)}) {
            Duration[] values = {SECOND, SECOND, SECOND};
            values[which] = bad;
            assertThatThrownBy(() -> new SyncProperties(values[0], values[1], values[2], SECOND))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(names[which]);
        }
    }

    @Test
    void refusesAMissingOrNegativeCooldown() {
        Duration negative = Duration.ofSeconds(-1);
        assertThatThrownBy(() -> new SyncProperties(SECOND, SECOND, SECOND, null))
                .hasMessageContaining("txagg.sync.cooldown");
        assertThatThrownBy(() -> new SyncProperties(SECOND, SECOND, SECOND, negative))
                .hasMessageContaining("txagg.sync.cooldown");
    }

    @Test
    void unsetTheCooldownIsSixtySecondsAndSettingItChangesIt() {
        assertThat(packaged(Map.of()).cooldown()).isEqualTo(Duration.ofSeconds(60));
        assertThat(packaged(Map.of("txagg.sync.cooldown", "5s")).cooldown()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void theBusinessZoneIsRequired() {
        assertThat(new BusinessZoneProperties(ZoneId.of("Africa/Johannesburg")).businessZone())
                .isEqualTo(ZoneId.of("Africa/Johannesburg"));
        assertThatThrownBy(() -> new BusinessZoneProperties(null)).isInstanceOf(IllegalArgumentException.class);
    }
}
