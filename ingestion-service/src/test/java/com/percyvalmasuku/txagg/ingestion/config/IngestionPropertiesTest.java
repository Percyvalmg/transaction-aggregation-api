package com.percyvalmasuku.txagg.ingestion.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class IngestionPropertiesTest {

    private static IngestionProperties bind(Map<String, Object> environment, Map<String, Object> yaml) {
        MutablePropertySources sources = new MutablePropertySources();
        sources.addLast(new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, environment));
        sources.addLast(new MapPropertySource("application.yaml", yaml));
        return new Binder(ConfigurationPropertySources.from(sources))
                .bindOrCreate("txagg.ingestion", IngestionProperties.class);
    }

    @Test
    void environmentVariableDocumentedInEnvExampleOverridesTheDefault() {
        IngestionProperties properties = bind(
                Map.of("TXAGG_INGESTION_CURSOR_LEASE", "45s"),
                Map.of("txagg.ingestion.cursor-lease", "2m"));

        assertThat(properties.cursorLease()).isEqualTo(Duration.ofSeconds(45));
    }

    @Test
    void defaultIsTwoMinutes() {
        assertThat(bind(Map.of(), Map.of("txagg.ingestion.cursor-lease", "2m")).cursorLease())
                .isEqualTo(Duration.ofMinutes(2));
    }

    @Test
    void zeroOrNegativeLeaseIsRefused() {
        for (String lease : List.of("0s", "-1s")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> bind(Map.of(), Map.of("txagg.ingestion.cursor-lease", lease)))
                    .isInstanceOf(BindException.class);
        }
    }
}
