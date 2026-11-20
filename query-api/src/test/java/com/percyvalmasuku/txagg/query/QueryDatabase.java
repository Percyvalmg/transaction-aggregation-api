package com.percyvalmasuku.txagg.query;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * A PostgreSQL container on the compose image with the shared init script, and the properties a
 * service context needs to run on it as the {@code query} role. Passwords are generated per run:
 * no credential is written down anywhere.
 */
final class QueryDatabase {

    private final String ownPassword = UUID.randomUUID().toString();
    private final PostgreSQLContainer container;

    private QueryDatabase() {
        container = new PostgreSQLContainer(ComposeFile.image("postgres"))
                .withDatabaseName("txagg")
                .withUsername("txagg_admin")
                .withPassword(UUID.randomUUID().toString())
                .withEnv("INGESTION_DB_PASSWORD", UUID.randomUUID().toString())
                .withEnv("CATEGORISER_DB_PASSWORD", UUID.randomUUID().toString())
                .withEnv("QUERY_DB_PASSWORD", ownPassword)
                .withEnv("REGISTRY_DB_PASSWORD", UUID.randomUUID().toString())
                .withCopyFileToContainer(
                        MountableFile.forHostPath(ComposeFile.postgresInitScript(), 0755),
                        "/docker-entrypoint-initdb.d/01-roles-and-schemas.sh");
        container.start();
    }

    /** A fresh database, for one test class. Stopped by Testcontainers at exit. */
    static QueryDatabase fresh() {
        return new QueryDatabase();
    }

    PostgreSQLContainer container() {
        return container;
    }

    /**
     * Properties of a service context on this database; no OTLP backend in tests. The token
     * settings name no server: keys are fetched only when a token arrives, and tests that send one
     * replace them.
     */
    Map<String, Object> properties() {
        return Map.of(
                "txagg.db.host", container.getHost(),
                "txagg.db.port", container.getMappedPort(5432),
                "txagg.db.name", container.getDatabaseName(),
                "txagg.db.password", ownPassword,
                "txagg.auth.jwk-set-uri", TestTokens.UNUSED_JWK_SET_URI,
                "txagg.auth.issuer-uri", TestTokens.UNUSED_ISSUER,
                "management.otlp.metrics.export.enabled", false,
                "management.tracing.export.otlp.enabled", false);
    }

    /**
     * The service on this database without its web server or Kafka: the address only satisfies the
     * placeholder, nothing is declared and the listener does not start. The caller closes it.
     */
    ConfigurableApplicationContext startWithoutWebOrKafka() {
        Map<String, Object> service = new HashMap<>(properties());
        service.put("txagg.kafka.bootstrap-servers", "localhost:9");
        service.put("txagg.registry.url", "http://localhost:9");
        service.put("spring.kafka.admin.auto-create", false);
        service.put("spring.kafka.listener.auto-startup", false);
        service.put("logging.level.org.apache.kafka", "OFF");
        return new SpringApplicationBuilder(QueryApiApplication.class)
                .web(WebApplicationType.NONE)
                .run(arguments(service));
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
