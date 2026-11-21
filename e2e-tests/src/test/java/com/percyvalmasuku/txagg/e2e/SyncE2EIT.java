package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.parallel.Isolated;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * On-demand sync against the running stack (Story 6.3): one Keycloak token is accepted by both
 * {@code query-api} and {@code ingestion-service}, both refuse a bad token with the same problem,
 * and a sync's new records reach {@code GET /transactions}, with every source or with POS failed
 * through the mock's admin endpoint.
 *
 * <p>Needs the stack started with {@code compose.e2e.yaml}, whose sync cooldown is off. POS is
 * failed for every customer and a Keycloak user is added for a moment, so no other e2e class may
 * run alongside this one. Each test starts and ends with POS healed and its breaker reported
 * closed, so no other sync or class meets it open.
 */
@Isolated
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SyncE2EIT {

    private static final String USER = "demo-salon";
    /** Added for one test and removed again; DemoCustomersIT expects only the demo users. */
    private static final String USER_WITHOUT_CUSTOMER = "e2e-without-customer-id";
    private static final String FAILED = "POS";
    private static final int EMITTED = 2;
    private static final Duration DEADLINE = Duration.ofMinutes(2);

    private String token;
    private String customerId;

    @BeforeEach
    void everySourceNormal() {
        healPosAndAwaitItsBreakerClosed();
        token = Keycloak.userToken(USER);
        customerId = Keycloak.claims(token).path("customer_id").asString();
        assertThat(customerId).as("customer_id claim of %s", USER).isNotBlank();
    }

    /** Also after a failed test, so no later sync or class meets POS failed or its breaker open. */
    @AfterEach
    void healPosAndAwaitItsBreakerClosed() {
        HttpResponse<String> response = Stack.delete(faults());
        assertThat(response.statusCode()).as("DELETE %s faults", FAILED).isEqualTo(200);
        Await.until("POS breaker is reported closed", DEADLINE, () -> Prometheus.breakerState("pos", "closed") == 1);
    }

    // --- One token, two services ------------------------------------------------------------------

    @Test
    @Order(1)
    void oneTokenFromKeycloakIsAcceptedByQueryApiAndIngestionService() {
        HttpResponse<String> list = Stack.get(Stack.queryApi() + "/transactions", Stack.bearer(token));
        HttpResponse<String> sync = requestSync();

        assertThat(list.statusCode()).as("GET /transactions with the token").isEqualTo(200);
        assertThat(sync.statusCode()).as("POST /syncs with the same token: %s", sync.body()).isEqualTo(202);
        awaitEnd(location(sync));
    }

    @Test
    @Order(2)
    void withoutATokenBothServicesAnswerTheSameProblem() {
        assertSameRefusal(Map.of(), 401, "unauthenticated");
    }

    @Test
    @Order(3)
    void aTokenForAnotherAudienceGetsTheSameProblemFromBothServices() {
        assertSameRefusal(Stack.bearer(Keycloak.otherAudienceToken(USER)), 401, "unauthenticated");
    }

    @Test
    @Order(4)
    void aTokenWithoutCustomerIdGetsTheSameProblemFromBothServices() {
        try {
            assertSameRefusal(Stack.bearer(Keycloak.userWithoutCustomerIdToken(USER_WITHOUT_CUSTOMER)),
                    403, "forbidden");
        } finally {
            Keycloak.deleteUser(USER_WITHOUT_CUSTOMER);
        }
    }

    @Test
    @Order(5)
    void otherRefusalsOfAValidTokenAreTheSameProblemFromBothServices() {
        String unknownSync = "/syncs/" + UUID.randomUUID();
        Map<String, String> bearer = Stack.bearer(token);

        assertSameProblem(404, "not-found", Stack.get(Stack.queryApi() + "/no-such-path", bearer),
                Stack.get(Stack.ingestionService() + "/no-such-path", bearer));
        assertSameProblem(400, "unsupported-api-version",
                Stack.get(Stack.queryApi() + "/transactions", with(bearer, "API-Version", "2")),
                Stack.get(Stack.ingestionService() + unknownSync, with(bearer, "API-Version", "2")));
        assertSameProblem(405, "method-not-allowed", Stack.delete(Stack.queryApi() + "/transactions", bearer),
                Stack.delete(Stack.ingestionService() + unknownSync, bearer));
        assertSameProblem(406, "not-acceptable",
                Stack.get(Stack.queryApi() + "/transactions", with(bearer, "Accept", "application/xml")),
                Stack.get(Stack.ingestionService() + unknownSync, with(bearer, "Accept", "application/xml")));
    }

    // --- A sync's records reach the read model ------------------------------------------------------

    @Test
    @Order(6)
    void aSyncOfEverySourceIsCompleteAndItsNewRecordsAreListed() {
        Instant transactedAt = emitForEverySource(Duration.ofDays(2));

        JsonNode sync = awaitEnd(location(requestSync()));

        assertThat(sync.path("status").asString()).as("sync %s", sync).isEqualTo("COMPLETE");
        assertThat(sync.path("sources")).hasSize(MockSources.SOURCES.size()).allSatisfy(source ->
                assertThat(source.path("status").asString()).as("%s", source).isEqualTo("DONE"));
        awaitListed(MockSources.SOURCES, transactedAt);
    }

    @Test
    @Order(7)
    void aSyncWithOneSourceFailedIsPartialAndTheOtherSourcesRecordsAreListed() {
        HttpResponse<String> failed = Stack.putJson(faults(), "{\"errorRate\":1}");
        assertThat(failed.statusCode()).as("PUT %s faults", FAILED).isEqualTo(200);
        Instant transactedAt = emitForEverySource(Duration.ofDays(3));

        JsonNode sync = awaitEnd(location(requestSync()));

        assertThat(sync.path("status").asString()).as("sync %s", sync).isEqualTo("PARTIAL");
        List<String> healthy = new ArrayList<>();
        for (JsonNode source : sync.path("sources")) {
            String name = source.path("source").asString();
            if (FAILED.equals(name)) {
                assertThat(source.path("status").asString()).as("%s", source).isEqualTo("FAILED");
                assertThat(source.path("failureReason").asString())
                        .as("%s", source).isIn("SOURCE_UNAVAILABLE", "TIMEOUT", "REJECTED");
            } else {
                assertThat(source.path("status").asString()).as("%s", source).isEqualTo("DONE");
                healthy.add(name);
            }
        }
        assertThat(healthy).hasSize(MockSources.SOURCES.size() - 1);
        awaitListed(healthy, transactedAt);
        assertThat(listed(FAILED, transactedAt)).as("POS records while POS fails").isZero();
    }

    // --- Helpers ------------------------------------------------------------------------------------

    /**
     * Sends {@code headers} to {@code GET /transactions} and to {@code POST /syncs}: both answer
     * {@code status} with the problem {@code code} and the same body, but for any {@code instance}.
     */
    private static void assertSameRefusal(Map<String, String> headers, int status, String code) {
        assertSameProblem(status, code, Stack.get(Stack.queryApi() + "/transactions", headers),
                Stack.post(Stack.ingestionService() + "/syncs", headers));
    }

    /**
     * {@code query} and {@code ingestion} both answer {@code status} with the problem {@code code},
     * the same body but for any {@code instance}, and the same {@code WWW-Authenticate} challenge.
     */
    private static void assertSameProblem(
            int status, String code, HttpResponse<String> query, HttpResponse<String> ingestion) {
        List<ObjectNode> bodies = new ArrayList<>();
        for (HttpResponse<String> response : List.of(query, ingestion)) {
            String service = response.uri().getPort() + " " + response.uri().getPath();
            assertThat(response.statusCode()).as("%s: %s", service, response.body()).isEqualTo(status);
            assertThat(response.headers().firstValue("Content-Type")).as(service)
                    .hasValueSatisfying(type -> assertThat(type).startsWith("application/problem+json"));
            ObjectNode body = (ObjectNode) Stack.json(response);
            assertThat(body.path("type").asString()).as(service).isEqualTo("urn:txagg:problem:" + code);
            // The request path, where a service writes one, differs by service.
            body.remove("instance");
            bodies.add(body);
        }
        assertThat(bodies.get(1)).as("ingestion-service's problem, but for its instance").isEqualTo(bodies.get(0));
        assertThat(ingestion.headers().allValues("WWW-Authenticate")).as("WWW-Authenticate of a %d", status)
                .isEqualTo(query.headers().allValues("WWW-Authenticate"));
    }

    private static Map<String, String> with(Map<String, String> headers, String name, String value) {
        Map<String, String> more = new HashMap<>(headers);
        more.put(name, value);
        return more;
    }

    /** Emits new records of every source for the customer, at a past time no other run used. */
    private Instant emitForEverySource(Duration ago) {
        Instant transactedAt = Instant.now().minus(ago).truncatedTo(ChronoUnit.SECONDS);
        for (String source : MockSources.SOURCES) {
            MockSources.emit(source, customerId, EMITTED, transactedAt);
        }
        return transactedAt;
    }

    private HttpResponse<String> requestSync() {
        return Stack.post(Stack.ingestionService() + "/syncs", Stack.bearer(token));
    }

    private static String location(HttpResponse<String> response) {
        assertThat(response.statusCode()).as("POST /syncs: %s", response.body()).isEqualTo(202);
        return response.headers().firstValue("Location").orElseThrow();
    }

    /** Polls {@code GET /syncs/{id}} until the sync is no longer in progress. */
    private JsonNode awaitEnd(String location) {
        Supplier<JsonNode> read = () -> {
            HttpResponse<String> response = Stack.get(Stack.ingestionService() + location, Stack.bearer(token));
            assertThat(response.statusCode()).as("GET %s: %s", location, response.body()).isEqualTo(200);
            return Stack.json(response);
        };
        Await.until("sync " + location + " ends", DEADLINE,
                () -> Set.of("COMPLETE", "PARTIAL", "FAILED").contains(read.get().path("status").asString()));
        return read.get();
    }

    private void awaitListed(List<String> sources, Instant transactedAt) {
        Await.until(sources + " records emitted before the sync are listed", DEADLINE,
                () -> sources.stream().allMatch(source -> listed(source, transactedAt) == EMITTED));
    }

    private long listed(String source, Instant transactedAt) {
        return MockSources.emitted(WalkthroughIT.allTransactions(token), source, transactedAt).size();
    }

    private static String faults() {
        return Stack.mockSources() + "/admin/sources/" + FAILED + "/faults";
    }
}
