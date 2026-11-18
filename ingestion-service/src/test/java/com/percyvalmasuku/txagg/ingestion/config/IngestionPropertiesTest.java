package com.percyvalmasuku.txagg.ingestion.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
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

class IngestionPropertiesTest {

    /** The defaults of {@code application.yaml}. */
    private static Map<String, Object> yaml() {
        Map<String, Object> yaml = new HashMap<>();
        yaml.put("txagg.ingestion.cursor-lease", "2m");
        yaml.put("txagg.ingestion.poll-interval", "30s");
        yaml.put("txagg.ingestion.scheduler.enabled", "true");
        yaml.put("txagg.ingestion.card.base-url", "http://mock-sources:8080");
        yaml.put("txagg.ingestion.card.connect-timeout", "2s");
        yaml.put("txagg.ingestion.card.response-timeout", "5s");
        yaml.put("txagg.ingestion.eft.base-url", "http://mock-sources:8080");
        yaml.put("txagg.ingestion.eft.connect-timeout", "2s");
        yaml.put("txagg.ingestion.eft.response-timeout", "5s");
        yaml.put("txagg.ingestion.cash-voucher.base-url", "http://mock-sources:8080");
        yaml.put("txagg.ingestion.cash-voucher.connect-timeout", "2s");
        yaml.put("txagg.ingestion.cash-voucher.response-timeout", "5s");
        yaml.put("txagg.ingestion.pos.base-url", "http://mock-sources:8080");
        yaml.put("txagg.ingestion.pos.connect-timeout", "2s");
        yaml.put("txagg.ingestion.pos.response-timeout", "5s");
        return yaml;
    }

    private static Map<String, Object> yamlWith(String name, String value) {
        Map<String, Object> yaml = yaml();
        yaml.put(name, value);
        return yaml;
    }

    private static IngestionProperties bind(Map<String, Object> environment, Map<String, Object> yaml) {
        MutablePropertySources sources = new MutablePropertySources();
        sources.addLast(new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, environment));
        sources.addLast(new MapPropertySource("application.yaml", yaml));
        return new Binder(ConfigurationPropertySources.from(sources))
                .bindOrCreate("txagg.ingestion", IngestionProperties.class);
    }

    @Test
    void environmentVariablesDocumentedInEnvExampleOverrideTheDefaults() {
        IngestionProperties properties = bind(
                Map.ofEntries(
                        Map.entry("TXAGG_INGESTION_CURSOR_LEASE", "45s"),
                        Map.entry("TXAGG_INGESTION_POLL_INTERVAL", "1s"),
                        Map.entry("TXAGG_INGESTION_SCHEDULER_ENABLED", "false"),
                        Map.entry("TXAGG_INGESTION_CARD_BASE_URL", "http://localhost:8082"),
                        Map.entry("TXAGG_INGESTION_CARD_CONNECT_TIMEOUT", "300ms"),
                        Map.entry("TXAGG_INGESTION_CARD_RESPONSE_TIMEOUT", "750ms"),
                        Map.entry("TXAGG_INGESTION_EFT_BASE_URL", "http://localhost:8083"),
                        Map.entry("TXAGG_INGESTION_EFT_CONNECT_TIMEOUT", "400ms"),
                        Map.entry("TXAGG_INGESTION_EFT_RESPONSE_TIMEOUT", "900ms"),
                        Map.entry("TXAGG_INGESTION_CASH_VOUCHER_BASE_URL", "http://localhost:8084"),
                        Map.entry("TXAGG_INGESTION_CASH_VOUCHER_CONNECT_TIMEOUT", "450ms"),
                        Map.entry("TXAGG_INGESTION_CASH_VOUCHER_RESPONSE_TIMEOUT", "950ms"),
                        Map.entry("TXAGG_INGESTION_POS_BASE_URL", "http://localhost:8085"),
                        Map.entry("TXAGG_INGESTION_POS_CONNECT_TIMEOUT", "550ms"),
                        Map.entry("TXAGG_INGESTION_POS_RESPONSE_TIMEOUT", "1050ms")),
                yaml());

        assertThat(properties.cursorLease()).isEqualTo(Duration.ofSeconds(45));
        assertThat(properties.pollInterval()).isEqualTo(Duration.ofSeconds(1));
        assertThat(properties.scheduler().enabled()).isFalse();
        assertThat(properties.card().baseUrl()).isEqualTo(URI.create("http://localhost:8082"));
        assertThat(properties.card().connectTimeout()).isEqualTo(Duration.ofMillis(300));
        assertThat(properties.card().responseTimeout()).isEqualTo(Duration.ofMillis(750));
        assertThat(properties.eft().baseUrl()).isEqualTo(URI.create("http://localhost:8083"));
        assertThat(properties.eft().connectTimeout()).isEqualTo(Duration.ofMillis(400));
        assertThat(properties.eft().responseTimeout()).isEqualTo(Duration.ofMillis(900));
        assertThat(properties.cashVoucher().baseUrl()).isEqualTo(URI.create("http://localhost:8084"));
        assertThat(properties.cashVoucher().connectTimeout()).isEqualTo(Duration.ofMillis(450));
        assertThat(properties.cashVoucher().responseTimeout()).isEqualTo(Duration.ofMillis(950));
        assertThat(properties.pos().baseUrl()).isEqualTo(URI.create("http://localhost:8085"));
        assertThat(properties.pos().connectTimeout()).isEqualTo(Duration.ofMillis(550));
        assertThat(properties.pos().responseTimeout()).isEqualTo(Duration.ofMillis(1050));
    }

    @Test
    void defaults() {
        IngestionProperties properties = bind(Map.of(), yaml());

        assertThat(properties.cursorLease()).isEqualTo(Duration.ofMinutes(2));
        assertThat(properties.pollInterval()).isEqualTo(Duration.ofSeconds(30));
        assertThat(properties.scheduler().enabled()).isTrue();
        assertThat(properties.card().baseUrl()).isEqualTo(URI.create("http://mock-sources:8080"));
        assertThat(properties.card().connectTimeout()).isEqualTo(Duration.ofSeconds(2));
        assertThat(properties.card().responseTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(properties.eft().baseUrl()).isEqualTo(URI.create("http://mock-sources:8080"));
        assertThat(properties.eft().connectTimeout()).isEqualTo(Duration.ofSeconds(2));
        assertThat(properties.eft().responseTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(properties.cashVoucher().baseUrl()).isEqualTo(URI.create("http://mock-sources:8080"));
        assertThat(properties.cashVoucher().connectTimeout()).isEqualTo(Duration.ofSeconds(2));
        assertThat(properties.cashVoucher().responseTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(properties.pos().baseUrl()).isEqualTo(URI.create("http://mock-sources:8080"));
        assertThat(properties.pos().connectTimeout()).isEqualTo(Duration.ofSeconds(2));
        assertThat(properties.pos().responseTimeout()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void schedulerIsOnWhenNotMentioned() {
        Map<String, Object> yaml = yaml();
        yaml.remove("txagg.ingestion.scheduler.enabled");

        assertThat(bind(Map.of(), yaml).scheduler().enabled()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "txagg.ingestion.cursor-lease",
        "txagg.ingestion.poll-interval",
        "txagg.ingestion.card.connect-timeout",
        "txagg.ingestion.card.response-timeout",
        "txagg.ingestion.eft.connect-timeout",
        "txagg.ingestion.eft.response-timeout",
        "txagg.ingestion.cash-voucher.connect-timeout",
        "txagg.ingestion.cash-voucher.response-timeout",
        "txagg.ingestion.pos.connect-timeout",
        "txagg.ingestion.pos.response-timeout"
    })
    void zeroOrNegativeDurationIsRefused(String property) {
        for (String value : List.of("0s", "-1s")) {
            Map<String, Object> yaml = yamlWith(property, value);
            assertThatThrownBy(() -> bind(Map.of(), yaml))
                    .as("%s=%s", property, value)
                    .isInstanceOf(BindException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "txagg.ingestion.card.base-url", "txagg.ingestion.eft.base-url", "txagg.ingestion.cash-voucher.base-url",
        "txagg.ingestion.pos.base-url"
    })
    void missingBaseUrlIsRefused(String property) {
        Map<String, Object> yaml = yaml();
        yaml.remove(property);

        assertThatThrownBy(() -> bind(Map.of(), yaml)).isInstanceOf(BindException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"txagg.ingestion.eft.", "txagg.ingestion.cash-voucher.", "txagg.ingestion.pos."})
    void missingSourceSettingsAreRefused(String prefix) {
        Map<String, Object> yaml = yaml();
        yaml.keySet().removeIf(key -> key.startsWith(prefix));

        assertThatThrownBy(() -> bind(Map.of(), yaml)).isInstanceOf(BindException.class);
    }
}
