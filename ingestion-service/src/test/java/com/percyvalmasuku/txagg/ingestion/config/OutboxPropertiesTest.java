package com.percyvalmasuku.txagg.ingestion.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class OutboxPropertiesTest {

    /** The defaults of {@code application.yaml}. */
    private static Map<String, Object> yaml() {
        Map<String, Object> yaml = new HashMap<>();
        yaml.put("txagg.outbox.relay-interval", "1s");
        yaml.put("txagg.outbox.batch-size", "100");
        yaml.put("txagg.outbox.send-timeout", "10s");
        yaml.put("txagg.outbox.max-attempts", "5");
        yaml.put("txagg.outbox.relay.enabled", "true");
        return yaml;
    }

    private static Map<String, Object> yamlWith(String name, String value) {
        Map<String, Object> yaml = yaml();
        yaml.put(name, value);
        return yaml;
    }

    private static OutboxProperties bind(Map<String, Object> environment, Map<String, Object> yaml) {
        MutablePropertySources sources = new MutablePropertySources();
        sources.addLast(new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, environment));
        sources.addLast(new MapPropertySource("application.yaml", yaml));
        return new Binder(ConfigurationPropertySources.from(sources))
                .bindOrCreate("txagg.outbox", OutboxProperties.class);
    }

    @Test
    void environmentVariablesDocumentedInEnvExampleOverrideTheDefaults() {
        OutboxProperties properties = bind(
                Map.of(
                        "TXAGG_OUTBOX_RELAY_INTERVAL", "250ms",
                        "TXAGG_OUTBOX_BATCH_SIZE", "7",
                        "TXAGG_OUTBOX_SEND_TIMEOUT", "3s",
                        "TXAGG_OUTBOX_MAX_ATTEMPTS", "2",
                        "TXAGG_OUTBOX_RELAY_ENABLED", "false"),
                yaml());

        assertThat(properties.relayInterval()).isEqualTo(Duration.ofMillis(250));
        assertThat(properties.batchSize()).isEqualTo(7);
        assertThat(properties.sendTimeout()).isEqualTo(Duration.ofSeconds(3));
        assertThat(properties.maxAttempts()).isEqualTo(2);
        assertThat(properties.relay().enabled()).isFalse();
    }

    @Test
    void defaults() {
        OutboxProperties properties = bind(Map.of(), yaml());

        assertThat(properties.relayInterval()).isEqualTo(Duration.ofSeconds(1));
        assertThat(properties.batchSize()).isEqualTo(100);
        assertThat(properties.sendTimeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(properties.maxAttempts()).isEqualTo(5);
        assertThat(properties.relay().enabled()).isTrue();
    }

    @Test
    void relayIsOnWhenNotMentioned() {
        Map<String, Object> yaml = yaml();
        yaml.remove("txagg.outbox.relay.enabled");

        assertThat(bind(Map.of(), yaml).relay().enabled()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"txagg.outbox.relay-interval", "txagg.outbox.send-timeout"})
    void zeroOrNegativeDurationIsRefused(String property) {
        for (String value : List.of("0s", "-1s")) {
            Map<String, Object> yaml = yamlWith(property, value);
            assertThatThrownBy(() -> bind(Map.of(), yaml))
                    .as("%s=%s", property, value)
                    .isInstanceOf(BindException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1"})
    void batchSizeBelowOneIsRefused(String value) {
        Map<String, Object> yaml = yamlWith("txagg.outbox.batch-size", value);

        assertThatThrownBy(() -> bind(Map.of(), yaml))
                .isInstanceOf(BindException.class);
    }

    @Test
    void maxAttemptsIsFiveWhenNotMentioned() {
        Map<String, Object> yaml = yaml();
        yaml.remove("txagg.outbox.max-attempts");

        assertThat(bind(Map.of(), yaml).maxAttempts()).isEqualTo(5);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1"})
    void maxAttemptsBelowOneIsRefused(String value) {
        Map<String, Object> yaml = yamlWith("txagg.outbox.max-attempts", value);

        assertThatThrownBy(() -> bind(Map.of(), yaml))
                .isInstanceOf(BindException.class);
    }
}
