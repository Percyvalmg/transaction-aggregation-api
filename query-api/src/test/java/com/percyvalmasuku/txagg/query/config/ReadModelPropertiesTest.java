package com.percyvalmasuku.txagg.query.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.ZoneId;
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

class ReadModelPropertiesTest {

    /** The defaults of {@code application.yaml}, beside other {@code txagg.*} keys. */
    private static Map<String, Object> yaml() {
        Map<String, Object> yaml = new HashMap<>();
        yaml.put("txagg.business-zone", "Africa/Johannesburg");
        yaml.put("txagg.kafka.partitions", "3");
        yaml.put("txagg.db.host", "postgres");
        return yaml;
    }

    private static ReadModelProperties bind(Map<String, Object> environment, Map<String, Object> yaml) {
        MutablePropertySources sources = new MutablePropertySources();
        sources.addLast(new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, environment));
        sources.addLast(new MapPropertySource("application.yaml", yaml));
        return new Binder(ConfigurationPropertySources.from(sources)).bindOrCreate("txagg", ReadModelProperties.class);
    }

    @Test
    void environmentVariableDocumentedInEnvExampleOverridesTheDefault() {
        ReadModelProperties properties = bind(Map.of("TXAGG_BUSINESS_ZONE", "Europe/London"), yaml());

        assertThat(properties.businessZone()).isEqualTo(ZoneId.of("Europe/London"));
    }

    @Test
    void defaultIsJohannesburgIgnoringTheOtherKeys() {
        assertThat(bind(Map.of(), yaml()).businessZone()).isEqualTo(ZoneId.of("Africa/Johannesburg"));
    }

    @Test
    void defaultHoldsWhenNotMentioned() {
        assertThat(bind(Map.of(), Map.of()).businessZone()).isEqualTo(ZoneId.of("Africa/Johannesburg"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Africa/Atlantis", "not a zone", "+25:00"})
    void unknownZoneIsRefused(String zone) {
        Map<String, Object> yaml = yaml();
        yaml.put("txagg.business-zone", zone);

        assertThatThrownBy(() -> bind(Map.of(), yaml)).isInstanceOf(BindException.class);
    }
}
