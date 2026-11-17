package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroup;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The platform criteria of Story 1.1, proven on the compose images with the shared init script:
 * own role and schema, Flyway history in that schema, liveness and readiness as the only Actuator
 * paths, readiness following Kafka, and JSON logs.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@ExtendWith(OutputCaptureExtension.class)
// The last test stops the broker for good; no other test class may reuse this context.
@DirtiesContext
class PlatformIT {

    private static final String OWN_SCHEMA = "query";
    private static final List<String> ALL_SCHEMAS = List.of("ingestion", "categoriser", "query", "registry");
    private static final List<String> OTHER_SCHEMAS =
            ALL_SCHEMAS.stream().filter(schema -> !schema.equals(OWN_SCHEMA)).toList();

    // Generated per run: no credential is written down anywhere.
    private static final String OWN_PASSWORD = UUID.randomUUID().toString();

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(ComposeFile.image("postgres"))
            .withDatabaseName("txagg")
            .withUsername("txagg_admin")
            .withPassword(UUID.randomUUID().toString())
            .withEnv("INGESTION_DB_PASSWORD", passwordFor("ingestion"))
            .withEnv("CATEGORISER_DB_PASSWORD", passwordFor("categoriser"))
            .withEnv("QUERY_DB_PASSWORD", passwordFor("query"))
            .withEnv("REGISTRY_DB_PASSWORD", UUID.randomUUID().toString())
            .withCopyFileToContainer(
                    MountableFile.forHostPath(ComposeFile.postgresInitScript(), 0755),
                    "/docker-entrypoint-initdb.d/01-roles-and-schemas.sh");

    private static final KafkaContainer KAFKA = new KafkaContainer(ComposeFile.image("kafka"));

    static {
        POSTGRES.start();
        KAFKA.start();
    }

    private static final HttpClient HTTP =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private Clock clock;

    @Autowired
    private HealthEndpointGroups healthGroups;

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) {
        registry.add("txagg.db.host", POSTGRES::getHost);
        registry.add("txagg.db.port", () -> POSTGRES.getMappedPort(5432));
        registry.add("txagg.db.name", POSTGRES::getDatabaseName);
        registry.add("txagg.db.password", () -> OWN_PASSWORD);
        registry.add("txagg.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        // No registry in this test: the read-model listener needs its address, not an answer, because
        // no event is published.
        registry.add("txagg.registry.url", () -> "http://localhost:9");
        // No token is sent: the probes are public. The key set is never fetched.
        registry.add("txagg.auth.jwk-set-uri", () -> TestTokens.UNUSED_JWK_SET_URI);
        registry.add("txagg.auth.issuer-uri", () -> TestTokens.UNUSED_ISSUER);
        // No OTLP backend in this test.
        registry.add("management.otlp.metrics.export.enabled", () -> false);
        registry.add("management.tracing.export.otlp.enabled", () -> false);
    }

    private static String passwordFor(String schema) {
        return schema.equals(OWN_SCHEMA) ? OWN_PASSWORD : UUID.randomUUID().toString();
    }

    @Test
    @Order(1)
    void connectsAsItsOwnRoleWithItsOwnSchemaCurrent() {
        assertThat(jdbc.sql("select current_user").query(String.class).single()).isEqualTo(OWN_SCHEMA);
        assertThat(jdbc.sql("select current_schema()").query(String.class).single()).isEqualTo(OWN_SCHEMA);
    }

    @Test
    @Order(1)
    void initScriptCreatesEachRoleAsOwnerOfItsSchema() throws Exception {
        List<String> owned = asAdmin(
                "select n.nspname || ':' || r.rolname from pg_namespace n join pg_roles r on r.oid = n.nspowner"
                        + " where n.nspname in ('ingestion', 'categoriser', 'query', 'registry') order by 1");

        assertThat(owned).containsExactly(
                "categoriser:categoriser", "ingestion:ingestion", "query:query", "registry:registry");
    }

    @Test
    @Order(1)
    void flywayHistoryTableLiesInTheOwnSchemaOnly() throws Exception {
        List<String> schemas =
                asAdmin("select schemaname from pg_tables where tablename = 'flyway_schema_history'");

        assertThat(schemas).containsExactly(OWN_SCHEMA);
    }

    @Test
    @Order(1)
    void roleCannotCreateInPublic() {
        assertThat(jdbc.sql("select has_schema_privilege(current_user, 'public', 'CREATE')"
                                + " or has_schema_privilege(current_user, 'public', 'USAGE')")
                        .query(Boolean.class)
                        .single())
                .isFalse();

        assertThatThrownBy(() -> jdbc.sql("create table public.platform_it_probe (id int)").update())
                .satisfies(e -> assertThat(NestedExceptionUtils.getMostSpecificCause(e))
                        .hasMessageContaining("permission denied for schema public"));
    }

    @Test
    @Order(1)
    void roleCannotReadOrWriteAnotherSchema() throws Exception {
        for (String other : OTHER_SCHEMAS) {
            asAdmin("create table if not exists " + other + ".platform_it_probe (id int)");

            assertThat(jdbc.sql("select has_schema_privilege(current_user, :schema, 'USAGE')"
                                    + " or has_schema_privilege(current_user, :schema, 'CREATE')")
                            .param("schema", other)
                            .query(Boolean.class)
                            .single())
                    .as("privilege on schema %s", other)
                    .isFalse();
            assertThatThrownBy(() -> jdbc.sql("select count(*) from " + other + ".platform_it_probe")
                            .query(Long.class)
                            .single())
                    .satisfies(e -> assertThat(NestedExceptionUtils.getMostSpecificCause(e))
                            .hasMessageContaining("permission denied for schema " + other));
            assertThatThrownBy(() -> jdbc.sql("create table " + other + ".platform_it_intruder (id int)")
                            .update())
                    .satisfies(e -> assertThat(NestedExceptionUtils.getMostSpecificCause(e))
                            .hasMessageContaining("permission denied for schema " + other));
        }
    }

    @Test
    @Order(1)
    void clockBeanIsUtc() {
        assertThat(clock.getZone().getId()).isEqualTo("Z");
    }

    @Test
    @Order(1)
    void readinessGroupReflectsDatabaseAndKafka() {
        HealthEndpointGroup readiness = healthGroups.get("readiness");

        assertThat(readiness.isMember("db")).as("db in readiness").isTrue();
        assertThat(readiness.isMember("kafka")).as("kafka in readiness").isTrue();
        assertThat(healthGroups.get("liveness").isMember("db")).as("db in liveness").isFalse();
        assertThat(healthGroups.get("liveness").isMember("kafka")).as("kafka in liveness").isFalse();
    }

    @Test
    @Order(1)
    void livenessAndReadinessAreUp() throws Exception {
        assertThat(get("/actuator/health/liveness").statusCode()).isEqualTo(200);

        HttpResponse<String> readiness = get("/actuator/health/readiness");
        assertThat(readiness.statusCode()).isEqualTo(200);
        assertThat(readiness.body()).contains("\"status\":\"UP\"");
    }

    @ParameterizedTest
    @Order(1)
    @ValueSource(strings = {
        "/actuator",
        "/actuator/",
        "/actuator/health",
        "/actuator/health/",
        "/actuator/health/db",
        "/actuator/health/kafka",
        "/actuator/health/readiness/db",
        "/actuator/health/readiness/kafka",
        "/actuator/health/liveness/livenessState",
        "/actuator/info",
        "/actuator/env",
        "/actuator/metrics",
        "/actuator/prometheus",
        "/actuator/loggers",
        "/actuator/flyway",
        "/%61ctuator/health",
        "/actuator/%68ealth",
        "/actuator;x=1/health",
        "/actuator/health;x=1",
        "/actuator/health/readiness;x=1/db",
        "/actuator/health/readiness/",
        "//actuator/health"
    })
    void noOtherActuatorPathAnswers(String path) throws Exception {
        assertThat(get(path).statusCode()).as(path).isEqualTo(404);
    }

    @Test
    @Order(1)
    void logLinesAreStructuredJson(CapturedOutput output) {
        String marker = "platform-it-" + UUID.randomUUID();
        LoggerFactory.getLogger(PlatformIT.class).info(marker);

        // The capture starts before the application does: the test harness writes plain lines until
        // Spring Boot configures logging. From the application's first line on, every line is JSON.
        List<JsonNode> lines = output.getOut()
                .lines()
                .filter(line -> !line.isBlank())
                .dropWhile(line -> !line.startsWith("{"))
                .map(line -> {
                    try {
                        return JsonMapper.shared().readTree(line);
                    } catch (RuntimeException e) {
                        throw new AssertionError("Not a JSON line: " + line, e);
                    }
                })
                .toList();

        assertThat(lines).isNotEmpty().allMatch(JsonNode::isObject, "is a JSON object");
        JsonNode json = lines.stream()
                .filter(line -> line.path("message").asString("").equals(marker))
                .findFirst()
                .orElseThrow();
        assertThat(json.at("/service/name").asString()).isEqualTo("query-api");
        assertThat(json.has("@timestamp")).isTrue();
    }

    /** Last: the broker does not come back. */
    @Test
    @Order(2)
    void readinessGoesDownAndLivenessStaysUpWhenKafkaStops() throws Exception {
        assertThat(get("/actuator/health/readiness").statusCode()).isEqualTo(200);

        KAFKA.stop();

        HttpResponse<String> readiness = get("/actuator/health/readiness");
        assertThat(readiness.statusCode()).isEqualTo(503);
        assertThat(readiness.body()).contains("\"status\":\"DOWN\"");
        assertThat(get("/actuator/health/liveness").statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static List<String> asAdmin(String sql) throws Exception {
        List<String> rows = new ArrayList<>();
        try (Connection connection = POSTGRES.createConnection("");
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
