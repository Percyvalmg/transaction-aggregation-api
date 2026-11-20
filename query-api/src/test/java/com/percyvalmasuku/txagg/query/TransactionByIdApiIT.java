package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The API suite of Story 5.1 over HTTP with signed test tokens: {@code GET /transactions/{id}}
 * answers an item of the list, and refuses another customer's id exactly as an unknown one.
 */
class TransactionByIdApiIT {

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();
    private static final TestTokens TOKENS = TestTokens.start();

    private static ApiContext api;

    @BeforeAll
    static void start() {
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.putAll(TOKENS.properties());
        api = ApiContext.start(properties);
    }

    @AfterAll
    static void stop() {
        if (api != null) {
            api.close();
        }
        TOKENS.close();
    }

    @Test
    void anOwnTransactionIsExactlyItsItemInTheList() throws Exception {
        UUID customer = UUID.randomUUID();
        UUID rent = insert(customer, "2026-11-16T23:30:00Z", "RENT_AND_PREMISES");
        UUID pending = insert(customer, "2026-11-16T22:00:00Z", null);
        String token = TOKENS.forCustomer(customer);

        JsonNode items = json(api.get("/transactions", bearer(token))).get("items");
        JsonNode categorised = json(api.get("/transactions/" + rent, bearer(token)));
        JsonNode awaiting = json(api.get("/transactions/" + pending, bearer(token)));

        assertThat(categorised).isEqualTo(items.get(0));
        assertThat(categorised.get("category").get("code").asString()).isEqualTo("RENT_AND_PREMISES");
        assertThat(categorised.get("group").get("code").asString()).isEqualTo("OPERATING");
        assertThat(categorised.get("transactedAt").asString()).isEqualTo("2026-11-17T01:30:00+02:00");
        assertThat(awaiting).isEqualTo(items.get(1));
        assertThat(awaiting.get("categorisationStatus").asString()).isEqualTo("PENDING");
        assertThat(awaiting.get("category").isNull()).isTrue();
        assertThat(awaiting.get("group").isNull()).isTrue();
    }

    @Test
    void anUpperCaseIdFindsTheTransactionAndItIsWrittenLowerCase() throws Exception {
        UUID customer = UUID.randomUUID();
        UUID id = insert(customer, "2026-11-16T10:00:00Z", null);

        JsonNode item = json(api.get("/transactions/" + id.toString().toUpperCase(Locale.ROOT),
                bearer(TOKENS.forCustomer(customer))));

        assertThat(item.get("id").asString()).isEqualTo(id.toString());
    }

    @Test
    void anotherCustomersTransactionIsNotFoundExactlyAsAnUnknownId() throws Exception {
        UUID theirs = insert(UUID.randomUUID(), "2026-11-16T10:00:00Z", "RENT_AND_PREMISES");
        String mine = TOKENS.forCustomer(UUID.randomUUID());

        HttpResponse<String> other = api.get("/transactions/" + theirs, bearer(mine));
        HttpResponse<String> unknown = api.get("/transactions/" + UUID.randomUUID(), bearer(mine));

        assertProblem(other, 404, "not-found");
        assertProblem(unknown, 404, "not-found");
        assertThat(other.body()).isEqualTo(unknown.body().replace(
                unknown.uri().getPath(), other.uri().getPath()));
        assertThat(other.body()).doesNotContain("Synthetic");
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "1-1-1-1-1", "12345678-1234-1234-1234-1234567890123"})
    void anIdThatIsNotAUuidIsABadRequestThatDoesNotRepeatIt(String id) throws Exception {
        HttpResponse<String> response = api.get("/transactions/" + id, bearer(TOKENS.forCustomer(UUID.randomUUID())));

        assertProblem(response, 400, "bad-request");
        assertThat(JsonMapper.shared().readTree(response.body()).get("detail").asString()).doesNotContain(id);
    }

    @Test
    void withoutATokenItIsUnauthenticated() throws Exception {
        HttpResponse<String> response = api.get("/transactions/" + UUID.randomUUID());

        assertProblem(response, 401, "unauthenticated");
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
    }

    @Test
    void aTokenWithoutCustomerIdIsForbidden() throws Exception {
        assertProblem(api.get("/transactions/" + UUID.randomUUID(), bearer(TOKENS.withoutCustomer())),
                403, "forbidden");
    }

    @Test
    void theTransactionAndItsProblemsConformToTheCommittedDescription() throws Exception {
        OpenApiInteractionValidator validator = OpenApiInteractionValidator
                .createForInlineApiSpecification(Files.readString(ComposeFile.path(OpenApiDocumentIT.COMMITTED)))
                .build();
        UUID customer = UUID.randomUUID();
        String token = TOKENS.forCustomer(customer);
        UUID categorised = insert(customer, "2026-11-16T10:00:00Z", "TRANSFERS");
        UUID pending = insert(customer, "2026-11-16T11:00:00Z", null);

        List<HttpResponse<String>> responses = List.of(
                api.get("/transactions/" + categorised, bearer(token)),
                api.get("/transactions/" + pending, bearer(token)),
                api.get("/transactions/" + UUID.randomUUID(), bearer(token)),
                api.get("/transactions/abc", bearer(token)));

        assertThat(responses).extracting(HttpResponse::statusCode).containsExactly(200, 200, 404, 400);
        for (HttpResponse<String> response : responses) {
            String path = response.uri().getPath();
            var report = validator.validateResponse(path, Request.Method.GET, SimpleResponse.Builder
                    .status(response.statusCode())
                    .withContentType(response.headers().firstValue("Content-Type").orElseThrow())
                    .withBody(response.body())
                    .build());
            assertThat(report.getMessages()).as(path + " " + response.body()).isEmpty();
        }
    }

    // --- Helpers -------------------------------------------------------------------------------

    /** A card row as the projection writes it, categorised by rule set 1 unless the code is null. */
    private static UUID insert(UUID customer, String transactedAt, String categoryCode) throws Exception {
        UUID id = UUID.randomUUID();
        String category = categoryCode == null ? "null, 'PENDING', null" : "'" + categoryCode + "', 'CATEGORISED', 1";
        DATABASE.asAdmin("insert into query.read_transaction (transaction_id, customer_id, source, source_txn_id,"
                + " amount, currency, direction, transacted_at, business_date, description, mcc, masked_card_ref,"
                + " category_code, categorisation_status, ruleset_version) values ('" + id + "', '" + customer
                + "', 'CARD', 'C-" + id + "', 150.0000, 'ZAR', 'DEBIT', '" + Instant.parse(transactedAt)
                + "', '2026-11-16', 'Synthetic purchase', '5411', '****1234', " + category + ")");
        return id;
    }

    private static String[] bearer(String token) {
        return new String[] {"Authorization", "Bearer " + token};
    }

    private static JsonNode json(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/json"));
        return JsonMapper.shared().readTree(response.body());
    }

    private static void assertProblem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
        JsonNode problem = JsonMapper.shared().readTree(response.body());
        assertThat(problem.get("type").asString()).isEqualTo("urn:txagg:problem:" + code);
        assertThat(problem.get("status").asInt()).isEqualTo(status);
    }
}
