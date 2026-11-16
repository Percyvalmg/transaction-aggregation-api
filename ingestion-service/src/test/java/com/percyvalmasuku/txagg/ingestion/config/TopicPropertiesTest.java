package com.percyvalmasuku.txagg.ingestion.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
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

class TopicPropertiesTest {

    /** The defaults of {@code application.yaml}, beside the other {@code txagg.kafka.*} keys. */
    private static Map<String, Object> yaml() {
        Map<String, Object> yaml = new HashMap<>();
        yaml.put("txagg.kafka.partitions", "3");
        yaml.put("txagg.kafka.replication-factor", "1");
        yaml.put("txagg.kafka.bootstrap-servers", "kafka:9092");
        yaml.put("txagg.kafka.health-timeout", "2s");
        return yaml;
    }

    private static Map<String, Object> yamlWith(String name, String value) {
        Map<String, Object> yaml = yaml();
        yaml.put(name, value);
        return yaml;
    }

    private static TopicProperties bind(Map<String, Object> environment, Map<String, Object> yaml) {
        MutablePropertySources sources = new MutablePropertySources();
        sources.addLast(new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, environment));
        sources.addLast(new MapPropertySource("application.yaml", yaml));
        return new Binder(ConfigurationPropertySources.from(sources))
                .bindOrCreate("txagg.kafka", TopicProperties.class);
    }

    @Test
    void environmentVariablesDocumentedInEnvExampleOverrideTheDefaults() {
        TopicProperties properties = bind(
                Map.of("TXAGG_KAFKA_PARTITIONS", "6", "TXAGG_KAFKA_REPLICATION_FACTOR", "3"), yaml());

        assertThat(properties.partitions()).isEqualTo(6);
        assertThat(properties.replicationFactor()).isEqualTo((short) 3);
    }

    @Test
    void defaultsIgnoringTheOtherKafkaKeys() {
        TopicProperties properties = bind(Map.of(), yaml());

        assertThat(properties.partitions()).isEqualTo(3);
        assertThat(properties.replicationFactor()).isEqualTo((short) 1);
    }

    @Test
    void defaultsHoldWhenNotMentioned() {
        TopicProperties properties = bind(Map.of(), Map.of());

        assertThat(properties.partitions()).isEqualTo(3);
        assertThat(properties.replicationFactor()).isEqualTo((short) 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"txagg.kafka.partitions", "txagg.kafka.replication-factor"})
    void zeroOrNegativeIsRefused(String property) {
        for (String value : new String[] {"0", "-1"}) {
            Map<String, Object> yaml = yamlWith(property, value);
            assertThatThrownBy(() -> bind(Map.of(), yaml))
                    .as("%s=%s", property, value)
                    .isInstanceOf(BindException.class);
        }
    }
}
