package com.percyvalmasuku.txagg.categoriser;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * PostgreSQL on the compose image with the shared init script, started for one test class. Every
 * password is generated per run: no credential is written down anywhere.
 */
final class CategoriserDatabase {

    static final String OWN_SCHEMA = "categoriser";

    private final String ownPassword = UUID.randomUUID().toString();
    private final PostgreSQLContainer container = new PostgreSQLContainer(ComposeFile.image("postgres"))
            .withDatabaseName("txagg")
            .withUsername("txagg_admin")
            .withPassword(UUID.randomUUID().toString())
            .withEnv("INGESTION_DB_PASSWORD", UUID.randomUUID().toString())
            .withEnv("CATEGORISER_DB_PASSWORD", ownPassword)
            .withEnv("QUERY_DB_PASSWORD", UUID.randomUUID().toString())
            .withEnv("REGISTRY_DB_PASSWORD", UUID.randomUUID().toString())
            .withCopyFileToContainer(
                    MountableFile.forHostPath(ComposeFile.postgresInitScript(), 0755),
                    "/docker-entrypoint-initdb.d/01-roles-and-schemas.sh");

    private CategoriserDatabase() {
        container.start();
    }

    /** A started database; Testcontainers stops it at exit. */
    static CategoriserDatabase start() {
        return new CategoriserDatabase();
    }

    PostgreSQLContainer container() {
        return container;
    }

    /** The service's connection settings, as the {@code categoriser} role; no OTLP backend in tests. */
    Map<String, Object> properties() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("txagg.db.host", container.getHost());
        properties.put("txagg.db.port", container.getMappedPort(5432));
        properties.put("txagg.db.name", container.getDatabaseName());
        properties.put("txagg.db.password", ownPassword);
        properties.put("management.otlp.metrics.export.enabled", false);
        properties.put("management.tracing.export.otlp.enabled", false);
        return properties;
    }

    /** {@link #properties()} for a {@code @SpringBootTest}. */
    void register(DynamicPropertyRegistry registry) {
        properties().forEach((name, value) -> registry.add(name, () -> value));
    }

    /** A client connected as the superuser, outside the service's role. */
    JdbcClient admin() {
        return JdbcClient.create(new DriverManagerDataSource(
                container.getJdbcUrl(), container.getUsername(), container.getPassword()));
    }
}
