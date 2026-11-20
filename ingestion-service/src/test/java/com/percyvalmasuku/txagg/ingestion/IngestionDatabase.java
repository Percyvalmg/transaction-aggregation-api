package com.percyvalmasuku.txagg.ingestion;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * A PostgreSQL container on the compose image with the shared init script, and the properties a
 * service context needs to run on it as the {@code ingestion} role. Passwords are generated per
 * run: no credential is written down anywhere.
 */
final class IngestionDatabase {

    private static IngestionDatabase shared;

    private final String ownPassword = UUID.randomUUID().toString();
    private final PostgreSQLContainer container;

    private IngestionDatabase() {
        container = new PostgreSQLContainer(ComposeFile.image("postgres"))
                .withDatabaseName("txagg")
                .withUsername("txagg_admin")
                .withPassword(UUID.randomUUID().toString())
                .withEnv("INGESTION_DB_PASSWORD", ownPassword)
                .withEnv("CATEGORISER_DB_PASSWORD", UUID.randomUUID().toString())
                .withEnv("QUERY_DB_PASSWORD", UUID.randomUUID().toString())
                .withEnv("REGISTRY_DB_PASSWORD", UUID.randomUUID().toString())
                .withCopyFileToContainer(
                        MountableFile.forHostPath(ComposeFile.postgresInitScript(), 0755),
                        "/docker-entrypoint-initdb.d/01-roles-and-schemas.sh");
        container.start();
    }

    /** A fresh database, for a test that needs one to itself. Stopped by Testcontainers at exit. */
    static IngestionDatabase fresh() {
        return new IngestionDatabase();
    }

    /** One database for every test class that shares a Spring context. */
    static synchronized IngestionDatabase shared() {
        if (shared == null) {
            shared = new IngestionDatabase();
        }
        return shared;
    }

    /**
     * Properties of a service context on this database. Kafka is not used by the store; the
     * bootstrap and registry addresses only satisfy their placeholders, the topic is not declared,
     * and the health client's connection warnings are silenced. The poll scheduler and the outbox
     * relay are off: a test drives ingestion and publishing itself.
     */
    Map<String, Object> properties() {
        return Map.ofEntries(
                Map.entry("txagg.db.host", container.getHost()),
                Map.entry("txagg.db.port", container.getMappedPort(5432)),
                Map.entry("txagg.db.name", container.getDatabaseName()),
                Map.entry("txagg.db.password", ownPassword),
                Map.entry("txagg.kafka.bootstrap-servers", "localhost:9"),
                Map.entry("txagg.registry.url", "http://localhost:9"),
                Map.entry("spring.kafka.admin.auto-create", false),
                Map.entry("management.otlp.metrics.export.enabled", false),
                Map.entry("management.tracing.export.otlp.enabled", false),
                Map.entry("logging.level.org.apache.kafka", "OFF"),
                // Only satisfy the placeholders: the key set is fetched when a token arrives.
                Map.entry("txagg.auth.jwk-set-uri", "http://localhost:9/unused/jwks"),
                Map.entry("txagg.auth.issuer-uri", "https://issuer.example.invalid/realms/unused"),
                Map.entry("txagg.ingestion.scheduler.enabled", false),
                // Checked once at start-up, then not for an hour: a test drives sync completion itself.
                Map.entry("txagg.sync.completion-check-interval", "1h"),
                Map.entry("txagg.outbox.relay.enabled", false));
    }

    /**
     * {@code properties} as command-line arguments, for a context started with
     * {@code SpringApplicationBuilder}: unlike default properties, they win over
     * {@code application.yaml}.
     */
    static String[] arguments(Map<String, Object> properties) {
        return properties.entrySet().stream()
                .map(entry -> "--" + entry.getKey() + "=" + entry.getValue())
                .toArray(String[]::new);
    }

    /** Runs SQL as the superuser, outside the service's role; returns the first column of each row. */
    List<String> asAdmin(String sql) throws Exception {
        List<String> rows = new ArrayList<>();
        try (Connection connection = container.createConnection("");
                Statement statement = connection.createStatement()) {
            if (statement.execute(sql)) {
                try (ResultSet results = statement.getResultSet()) {
                    while (results.next()) {
                        rows.add(results.getString(1));
                    }
                }
            }
        }
        return rows;
    }
}
