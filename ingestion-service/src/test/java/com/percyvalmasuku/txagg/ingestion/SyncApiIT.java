package com.percyvalmasuku.txagg.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.awaitility.Awaitility.await;

import com.nimbusds.jwt.JWTClaimsSet;
import com.percyvalmasuku.txagg.ingestion.application.IngestionStore;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The sync API of Story 6.1 over HTTP, with signed test tokens (no Keycloak): the whole service
 * under the demo profile with its poll scheduler off, so nothing but a sync can ingest, and its
 * relay on against Kafka and Apicurio Registry, so a sync can complete. Every source is the
 * packaged {@code mock-sources} image; faults go through its admin endpoint.
 */
class SyncApiIT {

    private static final Duration PATIENCE = Duration.ofSeconds(60);
    private static final Duration SOURCE_WAIT = Duration.ofSeconds(8);
    private static final Duration POS_RESPONSE_TIMEOUT = Duration.ofSeconds(1);
    private static final String PROBLEM_JSON = "application/problem+json";
    private static final List<String> SOURCES = List.of("CARD", "EFT", "CASH_VOUCHER", "POS");
    private static final String COMMITTED_DESCRIPTION = "docs/openapi/ingestion-service.json";

    private static final IngestionDatabase DATABASE = IngestionDatabase.fresh();
    private static final TestTokens TOKENS = TestTokens.start();
    private static final MockSources MOCK = MockSources.start();
    private static final KafkaContainer KAFKA = new KafkaContainer(ComposeFile.image("kafka"))
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");
    private static final GenericContainer<?> REGISTRY = new GenericContainer<>(ComposeFile.image("registry"))
            .withEnv("APICURIO_RULES_GLOBAL_COMPATIBILITY", "BACKWARD")
            .withExposedPorts(8080, 9000)
            .waitingFor(Wait.forHttp("/health/ready").forPort(9000).forStatusCode(200)
                    .withStartupTimeout(Duration.ofMinutes(2)));
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private static ConfigurableApplicationContext context;
    private static int port;
    private static Map<String, Object> serviceProperties;

    private final List<UUID> customers = MockSources.demoCustomers();

    @BeforeAll
    static void start() {
        KAFKA.start();
        REGISTRY.start();
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        serviceProperties = properties;
        properties.putAll(TOKENS.properties());
        properties.put("server.port", 0);
        properties.put("txagg.kafka.bootstrap-servers", KAFKA.getBootstrapServers());
        properties.put("txagg.registry.url",
                "http://" + REGISTRY.getHost() + ":" + REGISTRY.getMappedPort(8080) + "/apis/registry/v3");
        properties.put("spring.kafka.admin.auto-create", true);
        properties.put("txagg.outbox.relay.enabled", true);
        properties.put("txagg.outbox.relay-interval", "200ms");
        // Off: only a sync can ingest in this test.
        properties.put("txagg.ingestion.scheduler.enabled", false);
        properties.put("txagg.sync.completion-check-interval", "200ms");
        properties.put("txagg.sync.claim-retry-interval", "200ms");
        properties.put("txagg.sync.source-wait", SOURCE_WAIT.toMillis() + "ms");
        // Off here, so tests can sync one customer again at once; a second instance covers the cooldown.
        properties.put("txagg.sync.cooldown", "0s");
        for (String source : List.of("card", "eft", "cash-voucher", "pos")) {
            properties.put("txagg.ingestion." + source + ".base-url", MOCK.baseUrl());
        }
        properties.put("txagg.ingestion.pos.response-timeout", POS_RESPONSE_TIMEOUT.toMillis() + "ms");
        context = new SpringApplicationBuilder(IngestionServiceApplication.class)
                .profiles("demo")
                .run(IngestionDatabase.arguments(properties));
        port = Integer.parseInt(context.getEnvironment().getRequiredProperty("local.server.port"));
    }

    @AfterAll
    static void stop() {
        MOCK.resetAllFaults();
        if (context != null) {
            context.close();
        }
        TOKENS.close();
        MOCK.close();
    }

    @BeforeEach
    void everySourceNormalAndEveryBreakerClosed() {
        MOCK.resetAllFaults();
        context.getBean(CircuitBreakerRegistry.class).getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        BulkheadRegistry bulkheads = context.getBean(BulkheadRegistry.class);
        await().atMost(PATIENCE).until(() -> bulkheads.getAllBulkheads().stream()
                .allMatch(bulkhead -> bulkhead.getMetrics().getAvailableConcurrentCalls() == 2));
    }

    // --- A sync ingests and completes ------------------------------------------------------------

    @Test
    void aSyncIngestsNewRecordsWithoutAScheduledPollAndIsCompleteOnceTheyArePublished() throws Exception {
        UUID customer = customers.getFirst();
        List<String> emitted = new ArrayList<>();
        for (String source : SOURCES) {
            MOCK.emit(source, customer, 2).forEach(id -> emitted.add(source + ":" + id));
        }

        HttpResponse<String> requested = post(TOKENS.forCustomer(customer));

        assertThat(requested.statusCode()).isEqualTo(202);
        JsonNode created = json(requested);
        String location = requested.headers().firstValue("Location").orElseThrow();
        assertThat(location).isEqualTo("/syncs/" + created.get("id").asString());
        assertThat(created.get("status").asString()).isEqualTo("IN_PROGRESS");
        assertThat(created.get("requestedAt").asString()).endsWith("+02:00");
        assertThat(created.get("completedAt").isNull()).isTrue();
        assertThat(created.get("sources")).extracting(source -> source.get("source").asString())
                .containsExactlyElementsOf(SOURCES);

        JsonNode complete = awaitEnd(location, customer);
        assertThat(complete.get("status").asString()).isEqualTo("COMPLETE");
        assertThat(complete.get("completedAt").asString()).endsWith("+02:00");
        assertThat(complete.get("sources")).allSatisfy(source -> {
            assertThat(source.get("status").asString()).isEqualTo("DONE");
            assertThat(source.get("failureReason").isNull()).isTrue();
        });
        // Stored and published: COMPLETE means ingested and published.
        assertThat(DATABASE.asAdmin("""
                        select t.source || ':' || t.source_txn_id from ingestion.canonical_transaction t
                          join ingestion.outbox o on o.transaction_id = t.id
                         where t.customer_id = '%s' and o.published_at is not null""".formatted(customer)))
                .containsAll(emitted);
        assertThat(DATABASE.asAdmin("select count(*) from ingestion.outbox o join ingestion.canonical_transaction t"
                        + " on t.id = o.transaction_id where t.customer_id = '" + customer + "'"
                        + " and o.published_at is null"))
                .containsExactly("0");
    }

    @Test
    void theResponseComesBeforeAnySourceIsFetchedAndAHungSourceDelaysNoOther() throws Exception {
        UUID customer = customers.get(1);
        MOCK.setFaults("POS", "{\"hang\":true}");

        HttpResponse<String> requested = post(TOKENS.forCustomer(customer));

        assertThat(requested.statusCode()).isEqualTo(202);
        String location = requested.headers().firstValue("Location").orElseThrow();
        // The other three end while POS still hangs within its retries.
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(statuses(get(location, customer)))
                .containsExactly("DONE", "DONE", "DONE", "IN_PROGRESS"));
        JsonNode ended = awaitEnd(location, customer);
        assertThat(ended.get("status").asString()).isEqualTo("PARTIAL");
        assertThat(ended.at("/sources/3/failureReason").asString()).isEqualTo("TIMEOUT");
    }

    @Test
    void aFailingSourceIsFailedAsUnavailableAndTheOthersDoneSoTheSyncIsPartial() throws Exception {
        UUID customer = customers.get(2);
        MOCK.setFaults("POS", "{\"failNext\":3}");

        JsonNode ended = awaitEnd(location(post(TOKENS.forCustomer(customer))), customer);

        assertThat(ended.get("status").asString()).isEqualTo("PARTIAL");
        assertThat(statuses(ended)).containsExactly("DONE", "DONE", "DONE", "FAILED");
        assertThat(ended.at("/sources/3/failureReason").asString()).isEqualTo("SOURCE_UNAVAILABLE");
        assertThat(ended.at("/sources/0/failureReason").isNull()).isTrue();
    }

    @Test
    void aSourceItsBreakerRefusesIsRejectedAndEverySourceRefusedFailsTheSync() throws Exception {
        UUID customer = customers.getFirst();
        CircuitBreakerRegistry breakers = context.getBean(CircuitBreakerRegistry.class);
        breakers.circuitBreaker("pos").transitionToForcedOpenState();
        try {
            JsonNode partial = awaitEnd(location(post(TOKENS.forCustomer(customer))), customer);
            assertThat(partial.get("status").asString()).isEqualTo("PARTIAL");
            assertThat(partial.at("/sources/3/failureReason").asString()).isEqualTo("REJECTED");

            List.of("card", "eft", "cash-voucher").forEach(name ->
                    breakers.circuitBreaker(name).transitionToForcedOpenState());
            JsonNode failed = awaitEnd(location(post(TOKENS.forCustomer(customer))), customer);
            assertThat(failed.get("status").asString()).isEqualTo("FAILED");
            assertThat(failed.get("completedAt").isNull()).isFalse();
            assertThat(failed.get("sources")).allSatisfy(source -> {
                assertThat(source.get("status").asString()).isEqualTo("FAILED");
                assertThat(source.get("failureReason").asString()).isEqualTo("REJECTED");
            });
        } finally {
            breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        }
    }

    // --- A cursor held by a scheduled unit -----------------------------------------------------

    @Test
    void aHeldCursorIsInProgressUntilReleasedThenTheSyncRunsItsOwnUnitAndReadsLaterRecords() throws Exception {
        UUID customer = customers.get(1);
        IngestionStore store = context.getBean(IngestionStore.class);
        UUID scheduled = UUID.randomUUID();
        Instant now = Instant.now();
        assertThat(store.claim(Source.EFT, customer, scheduled, now, now.plus(Duration.ofMinutes(5)))).isPresent();
        List<String> later = MOCK.emit("EFT", customer, 2);

        String location = location(post(TOKENS.forCustomer(customer)));
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(statuses(get(location, customer)))
                .containsExactly("DONE", "IN_PROGRESS", "DONE", "DONE"));
        store.release(Source.EFT, customer, scheduled);

        JsonNode ended = awaitEnd(location, customer);
        assertThat(ended.get("status").asString()).isEqualTo("COMPLETE");
        assertThat(DATABASE.asAdmin("select source_txn_id from ingestion.canonical_transaction"
                        + " where source = 'EFT' and customer_id = '" + customer + "'"))
                .containsAll(later);
    }

    @Test
    void aCursorNotObtainedWithinTheSourceWaitFailsTheSourceWithTimeout() throws Exception {
        UUID customer = customers.get(2);
        IngestionStore store = context.getBean(IngestionStore.class);
        UUID scheduled = UUID.randomUUID();
        Instant now = Instant.now();
        assertThat(store.claim(Source.CARD, customer, scheduled, now, now.plus(Duration.ofMinutes(5)))).isPresent();
        try {
            JsonNode ended = awaitEnd(location(post(TOKENS.forCustomer(customer))), customer);

            assertThat(ended.get("status").asString()).isEqualTo("PARTIAL");
            assertThat(statuses(ended)).containsExactly("FAILED", "DONE", "DONE", "DONE");
            assertThat(ended.at("/sources/0/failureReason").asString()).isEqualTo("TIMEOUT");
        } finally {
            store.release(Source.CARD, customer, scheduled);
        }
    }

    // --- Tenancy, refusals and versioning --------------------------------------------------------

    @Test
    void anUnregisteredCustomerIsForbiddenAndNoSyncIsCreated() throws Exception {
        long before = Long.parseLong(DATABASE.asAdmin("select count(*) from ingestion.sync_job").getFirst());

        assertProblem(post(TOKENS.forCustomer(UUID.randomUUID())), 403, "forbidden");

        assertThat(DATABASE.asAdmin("select count(*) from ingestion.sync_job")).containsExactly(Long.toString(before));
    }

    @Test
    void anotherCustomersSyncAnUnknownIdAndAMalformedIdAreNotFound() throws Exception {
        UUID owner = customers.getFirst();
        String location = location(post(TOKENS.forCustomer(owner)));

        assertProblem(send(HttpRequest.newBuilder(uri(location)).GET(), TOKENS.forCustomer(customers.get(1))),
                404, "not-found");
        assertProblem(send(HttpRequest.newBuilder(uri("/syncs/" + UUID.randomUUID())).GET(),
                TOKENS.forCustomer(owner)), 404, "not-found");
        assertProblem(send(HttpRequest.newBuilder(uri("/syncs/abc")).GET(), TOKENS.forCustomer(owner)),
                404, "not-found");
        awaitEnd(location, owner);
    }

    @Test
    void withoutAValidTokenBothEndpointsAreUnauthenticated() throws Exception {
        HttpResponse<String> post = HTTP.send(HttpRequest.newBuilder(uri("/syncs"))
                        .timeout(Duration.ofSeconds(15)).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> get = HTTP.send(HttpRequest.newBuilder(uri("/syncs/" + UUID.randomUUID()))
                .timeout(Duration.ofSeconds(15)).GET().build(), HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> badSignature = post(TOKENS.badSignature(customers.getFirst()));

        assertProblem(post, 401, "unauthenticated");
        assertProblem(get, 401, "unauthenticated");
        assertProblem(badSignature, 401, "unauthenticated");
        assertThat(post.headers().firstValue("WWW-Authenticate")).contains("Bearer");
    }

    /** The same refusals as on {@code query-api}'s {@code TransactionsApiIT} (Story 6.3). */
    static Stream<Named<UnaryOperator<JWTClaimsSet.Builder>>> refusedClaims() {
        Instant now = Instant.now();
        return Stream.of(
                Named.of("expired", claims -> claims.issueTime(Date.from(now.minus(Duration.ofHours(2))))
                        .expirationTime(Date.from(now.minus(Duration.ofHours(1))))),
                Named.of("another audience", claims -> claims.audience("account")),
                Named.of("another issuer", claims -> claims.issuer("https://elsewhere.example.invalid/realms/txagg")));
    }

    @ParameterizedTest
    @MethodSource("refusedClaims")
    void anExpiredTokenOrOneForAnotherAudienceOrIssuerIsUnauthenticated(UnaryOperator<JWTClaimsSet.Builder> change)
            throws Exception {
        assertProblem(post(TOKENS.forCustomer(customers.getFirst(), change)), 401, "unauthenticated");
    }

    @Test
    void aTokenWithoutCustomerIdIsForbidden() throws Exception {
        assertProblem(post(TOKENS.withoutCustomer()), 403, "forbidden");
    }

    static Stream<Object> notUuidClaims() {
        return Stream.of("customer-a", "1-1-1-1-1", 12345, UUID.randomUUID().toString().toUpperCase(Locale.ROOT));
    }

    @ParameterizedTest
    @MethodSource("notUuidClaims")
    void aTokenWhoseCustomerIdIsNotACanonicalUuidIsForbidden(Object claim) throws Exception {
        String token = TOKENS.forCustomer(customers.getFirst(), claims -> claims.claim("customer_id", claim));

        HttpResponse<String> response = post(token);

        assertProblem(response, 403, "forbidden");
        assertThat(response.body()).doesNotContain(String.valueOf(claim));
    }

    @Test
    void aKeySetOutOfReachIsServiceUnavailableNotAFailure() throws Exception {
        HttpResponse<String> response = postToSecondInstance(
                Map.of("txagg.auth.jwk-set-uri", TestTokens.UNUSED_JWK_SET_URI), customers.getFirst());

        assertProblem(response, 503, "service-unavailable");
    }

    // --- One sync in flight and the cooldown (Story 6.2) -----------------------------------------

    @Test
    void aSecondRequestWhileASyncIsInFlightGetsItsLocationAndCreatesNoOther() throws Exception {
        UUID customer = customers.get(1);
        MOCK.setFaults("POS", "{\"hang\":true}");
        long before = syncsOf(customer);

        String first = location(post(TOKENS.forCustomer(customer)));
        HttpResponse<String> again = post(TOKENS.forCustomer(customer));

        assertThat(location(again)).isEqualTo(first);
        assertThat(json(again).get("id").asString()).isEqualTo(first.substring("/syncs/".length()));
        assertThat(syncsOf(customer)).isEqualTo(before + 1);
        awaitEnd(first, customer);
    }

    @Test
    void concurrentRequestsCreateOneSyncAndEveryAnswerCarriesItsLocation() throws Exception {
        UUID customer = customers.get(2);
        MOCK.setFaults("POS", "{\"hang\":true}");
        long before = syncsOf(customer);
        String token = TOKENS.forCustomer(customer);
        List<CompletableFuture<HttpResponse<String>>> requests = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            requests.add(HTTP.sendAsync(HttpRequest.newBuilder(uri("/syncs"))
                            .timeout(Duration.ofSeconds(15))
                            .header("Authorization", "Bearer " + token)
                            .POST(HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.ofString()));
        }

        List<String> locations = new ArrayList<>();
        for (CompletableFuture<HttpResponse<String>> request : requests) {
            locations.add(location(request.get()));
        }
        assertThat(locations).containsOnly(locations.getFirst());
        assertThat(syncsOf(customer)).isEqualTo(before + 1);
        awaitEnd(locations.getFirst(), customer);
    }

    @Test
    void anotherCustomersSyncInFlightDoesNotStopMine() throws Exception {
        UUID theirs = customers.getFirst();
        UUID mine = customers.get(1);
        MOCK.setFaults("POS", "{\"hang\":true}");

        String theirLocation = location(post(TOKENS.forCustomer(theirs)));
        String myLocation = location(post(TOKENS.forCustomer(mine)));

        assertThat(myLocation).isNotEqualTo(theirLocation);
        awaitEnd(theirLocation, theirs);
        awaitEnd(myLocation, mine);
    }

    @Test
    void insideTheCooldownTheAnswerIsTooManyRequestsWithRetryAfterAndNoSyncIsCreated() throws Exception {
        UUID customer = UUID.randomUUID();
        // A customer of this test only, whose sync completed a moment ago.
        DATABASE.asAdmin("""
                insert into ingestion.customer_registry (customer_id) values ('%1$s');
                insert into ingestion.sync_job (id, customer_id, status, requested_at, completed_at)
                values (gen_random_uuid(), '%1$s', 'COMPLETE', now() - interval '3 seconds', now())"""
                .formatted(customer));

        HttpResponse<String> response = postToSecondInstance(Map.of("txagg.sync.cooldown", "60s"), customer);

        assertProblem(response, 429, "too-many-requests");
        assertThat(response.headers().firstValue("Retry-After")).hasValueSatisfying(retryAfter ->
                assertThat(Long.parseLong(retryAfter)).isBetween(1L, 60L));
        assertThat(syncsOf(customer)).isOne();
    }

    @Test
    void anUnsupportedVersionIsRefusedAndVersionOneIsServed() throws Exception {
        UUID customer = customers.getFirst();
        String location = location(post(TOKENS.forCustomer(customer)));

        HttpResponse<String> two = send(HttpRequest.newBuilder(uri(location)).GET(), TOKENS.forCustomer(customer),
                "API-Version", "2");
        HttpResponse<String> one = send(HttpRequest.newBuilder(uri(location)).GET(), TOKENS.forCustomer(customer),
                "API-Version", "1");

        assertProblem(two, 400, "unsupported-api-version");
        assertThat(one.statusCode()).isEqualTo(200);
        awaitEnd(location, customer);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/swagger-ui.html", "/v3/api-docs"})
    void theApiDescriptionAndSwaggerUiNeedNoToken(String path) throws Exception {
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(uri(path))
                        .timeout(Duration.ofSeconds(15)).GET().build(), HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> followed = response.statusCode() / 100 == 3
                ? HTTP.send(HttpRequest.newBuilder(uri(response.headers().firstValue("Location").orElseThrow()))
                        .timeout(Duration.ofSeconds(15)).GET().build(), HttpResponse.BodyHandlers.ofString())
                : response;

        assertThat(followed.statusCode()).isEqualTo(200);
        if (path.equals("/v3/api-docs")) {
            assertThat(json(followed).at("/paths").has("/syncs")).isTrue();
            assertThat(json(followed).at("/paths").has("/syncs/{id}")).isTrue();
        }
    }

    // --- The committed API description (Story 6.3) ---------------------------------------------

    /**
     * {@code docs/openapi/ingestion-service.json} is the description springdoc generates. On a
     * difference the generated one is written to {@code target/openapi/ingestion-service.json}:
     * review it and copy it over the committed file.
     */
    @Test
    void theCommittedDescriptionIsTheGeneratedOne() throws Exception {
        JsonNode generated = description();
        Path committed = ComposeFile.path(COMMITTED_DESCRIPTION);
        if (Files.exists(committed) && generated.equals(JsonMapper.shared().readTree(committed.toFile()))) {
            return;
        }
        Path written = Path.of("target", "openapi", "ingestion-service.json").toAbsolutePath();
        Files.createDirectories(written.getParent());
        Files.writeString(written, JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build()
                .writeValueAsString(generated) + "\n");
        fail(COMMITTED_DESCRIPTION + " differs from the description springdoc generates, written to " + written
                + ". Review it and copy it over " + COMMITTED_DESCRIPTION + ".");
    }

    @Test
    void theDescriptionHasBothOperationsTheVersionHeaderAndEveryAnswerOfASync() throws Exception {
        JsonNode description = description();
        JsonNode request = description.at("/paths/~1syncs/post");
        JsonNode follow = description.at("/paths/~1syncs~1{id}/get");

        for (JsonNode operation : List.of(request, follow)) {
            assertThat(operation.get("parameters").valueStream().map(parameter ->
                            parameter.get("in").asString() + ":" + parameter.get("name").asString()))
                    .contains("header:API-Version");
            assertThat(operation.at("/responses/401/content/application~1problem+json").isMissingNode()).isFalse();
        }
        assertThat(request.get("responses").propertyNames()).contains("202", "403", "429");
        assertThat(request.at("/responses/202/headers").has("Location")).isTrue();
        assertThat(request.at("/responses/429/headers").has("Retry-After")).isTrue();
        assertThat(follow.get("responses").propertyNames()).contains("200", "403", "404");
        assertThat(description.at("/info/description").asString())
                .contains("COMPLETE means ingested and published, not necessarily categorised");
    }

    // --- Helpers -----------------------------------------------------------------------------

    /**
     * {@code POST /syncs} as {@code customer} on a second instance of the service on the same
     * database, with {@code overrides}. It neither fails the first one's syncs at start-up nor
     * publishes.
     */
    private static HttpResponse<String> postToSecondInstance(Map<String, Object> overrides, UUID customer)
            throws Exception {
        Map<String, Object> properties = new HashMap<>(serviceProperties);
        properties.put("txagg.sync.recovery.enabled", false);
        properties.put("txagg.outbox.relay.enabled", false);
        properties.putAll(overrides);
        try (ConfigurableApplicationContext second = new SpringApplicationBuilder(IngestionServiceApplication.class)
                .profiles("demo")
                .run(IngestionDatabase.arguments(properties))) {
            int secondPort = Integer.parseInt(second.getEnvironment().getRequiredProperty("local.server.port"));
            return HTTP.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + secondPort + "/syncs"))
                            .timeout(Duration.ofSeconds(15))
                            .header("Authorization", "Bearer " + TOKENS.forCustomer(customer))
                            .POST(HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }

    private static JsonNode description() throws Exception {
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(uri("/v3/api-docs"))
                .timeout(Duration.ofSeconds(15)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return json(response);
    }

    private static long syncsOf(UUID customer) throws Exception {
        return Long.parseLong(DATABASE.asAdmin(
                "select count(*) from ingestion.sync_job where customer_id = '" + customer + "'").getFirst());
    }

    private static URI uri(String pathOrLocation) {
        return URI.create("http://localhost:" + port).resolve(pathOrLocation);
    }

    private static HttpResponse<String> post(String token) throws Exception {
        return send(HttpRequest.newBuilder(uri("/syncs")).POST(HttpRequest.BodyPublishers.noBody()), token);
    }

    private static JsonNode get(String location, UUID customer) throws Exception {
        HttpResponse<String> response =
                send(HttpRequest.newBuilder(uri(location)).GET(), TOKENS.forCustomer(customer));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json(response);
    }

    private static HttpResponse<String> send(HttpRequest.Builder request, String token, String... headers)
            throws Exception {
        request.timeout(Duration.ofSeconds(15)).header("Authorization", "Bearer " + token);
        if (headers.length > 0) {
            request.headers(headers);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String location(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(202);
        return response.headers().firstValue("Location").orElseThrow();
    }

    /** Polls the sync until it is no longer in progress. */
    private static JsonNode awaitEnd(String location, UUID customer) {
        JsonNode[] last = new JsonNode[1];
        await().atMost(PATIENCE).pollInterval(Duration.ofMillis(200)).untilAsserted(() -> {
            last[0] = get(location, customer);
            assertThat(last[0].get("status").asString()).isNotEqualTo("IN_PROGRESS");
        });
        return last[0];
    }

    private static List<String> statuses(JsonNode sync) {
        List<String> statuses = new ArrayList<>();
        sync.get("sources").forEach(source -> statuses.add(source.get("status").asString()));
        return statuses;
    }

    private static JsonNode json(HttpResponse<String> response) {
        return JsonMapper.shared().readTree(response.body());
    }

    private static void assertProblem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith(PROBLEM_JSON));
        JsonNode body = json(response);
        assertThat(body.get("type").asString()).isEqualTo("urn:txagg:problem:" + code);
        assertThat(body.get("status").asInt()).isEqualTo(status);
    }
}
