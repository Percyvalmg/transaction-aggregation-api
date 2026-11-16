package com.percyvalmasuku.txagg.categoriser;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.core.io.FileSystemResource;
import org.yaml.snakeyaml.Yaml;

/**
 * The service imports the Kafka client settings of {@code contracts} and overrides none of their
 * keys (AD-5): not in any {@code application*.yaml}, not through a {@code SPRING_KAFKA_*} variable
 * in {@code compose.yaml}.
 */
class SharedKafkaPropertiesTest {

    private static final String SHARED = "txagg-kafka.properties";
    private static final String SERVICE = "categoriser-service";
    private static final Path RESOURCES = Path.of("src/main/resources");

    private static Set<ConfigurationPropertyName> sharedKeys() throws IOException {
        Properties shared = new Properties();
        try (InputStream in = SharedKafkaPropertiesTest.class.getClassLoader().getResourceAsStream(SHARED)) {
            assertThat(in).as(SHARED + " on the classpath, from contracts").isNotNull();
            shared.load(in);
        }
        assertThat(shared).isNotEmpty();
        return shared.stringPropertyNames().stream().map(ConfigurationPropertyName::of).collect(Collectors.toSet());
    }

    private static List<Path> serviceConfigurationFiles() throws IOException {
        try (Stream<Path> files = Files.list(RESOURCES)) {
            return files.filter(file -> file.getFileName().toString().matches("application.*\\.(yaml|yml|properties)"))
                    .sorted()
                    .toList();
        }
    }

    private static Properties flattened(Path file) throws IOException {
        if (file.toString().endsWith(".properties")) {
            Properties properties = new Properties();
            try (Reader reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
            return properties;
        }
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new FileSystemResource(file));
        return yaml.getObject();
    }

    @Test
    void noServiceConfigurationFileSetsAKeyOfTheSharedFile() throws IOException {
        Set<ConfigurationPropertyName> shared = sharedKeys();
        List<Path> files = serviceConfigurationFiles();
        assertThat(files).extracting(file -> file.getFileName().toString()).contains("application.yaml");

        for (Path file : files) {
            List<String> overridden = flattened(file).stringPropertyNames().stream()
                    .filter(key -> shared.contains(ConfigurationPropertyName.adapt(key, '.')))
                    .toList();
            assertThat(overridden).as("keys of %s set in %s", SHARED, file.getFileName()).isEmpty();
        }
    }

    @Test
    void applicationYamlImportsTheSharedFile() throws IOException {
        Properties application = flattened(RESOURCES.resolve("application.yaml"));

        assertThat(application.getProperty("spring.config.import")).isEqualTo("classpath:" + SHARED);
    }

    @Test
    @SuppressWarnings("unchecked")
    void composeSetsNoSpringKafkaVariableOnTheService() throws IOException {
        Path compose = Path.of("").toAbsolutePath();
        while (!Files.exists(compose.resolve("compose.yaml"))) {
            compose = compose.getParent();
        }
        Map<String, Object> environment;
        try (Reader reader = Files.newBufferedReader(compose.resolve("compose.yaml"))) {
            Map<String, Object> services = (Map<String, Object>) ((Map<String, Object>) new Yaml().load(reader)).get("services");
            environment = (Map<String, Object>) ((Map<String, Object>) services.get(SERVICE)).get("environment");
        }

        assertThat(environment).containsKey("TXAGG_REGISTRY_URL");
        assertThat(environment.keySet()).noneMatch(name -> name.startsWith("SPRING_KAFKA_"));
    }
}
