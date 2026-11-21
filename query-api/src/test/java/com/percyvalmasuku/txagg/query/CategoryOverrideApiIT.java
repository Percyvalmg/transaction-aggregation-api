package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.percyvalmasuku.txagg.query.application.ApplyTransition;
import com.percyvalmasuku.txagg.query.application.Transition;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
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
 * {@code PUT /transactions/{id}/category} over HTTP with signed test tokens (Story 5.4): the override
 * shows on both transaction views, moves the amount in every spend aggregate and leaves cash flow
 * alone, and no categorised event changes it afterwards. Transactions are written through the use
 * case, so the rollups are the ones the projection keeps.
 */
class CategoryOverrideApiIT {

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();
    private static final TestTokens TOKENS = TestTokens.start();
    private static final String NOVEMBER = "from=2026-11-01&to=2026-11-30";
    private static final String DAY = "2026-11-10T08:00:00Z";
    private static final List<String> SPEND_PATHS = List.of(
            "/aggregates/spend/by-category?" + NOVEMBER,
            "/aggregates/spend/by-period?" + NOVEMBER + "&granularity=month",
            "/aggregates/spend/by-source?" + NOVEMBER);

    private static ApiContext api;
    private static ApplyTransition applyTransition;

    @BeforeAll
    static void start() {
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.putAll(TOKENS.properties());
        api = ApiContext.start(properties);
        applyTransition = api.bean(ApplyTransition.class);
    }

    @AfterAll
    static void stop() {
        if (api != null) {
            api.close();
        }
        TOKENS.close();
    }

    @Test
    void anOverrideShowsOnBothViewsMovesSpendToTheNewCategoryAndGroupAndLeavesCashFlow() throws Exception {
        UUID customer = UUID.randomUUID();
        ReadTransaction debit = categorise(ingest(customer, "40"), "UTILITIES");
        String cashFlow = get(customer, "/aggregates/cash-flow?" + NOVEMBER + "&granularity=day").toString();

        JsonNode overridden = ok(override(customer, debit.transactionId(), "BANK_FEES_AND_INTEREST"));

        assertThat(overridden.get("categorisationStatus").asString()).isEqualTo("OVERRIDDEN");
        assertThat(overridden.get("category").get("code").asString()).isEqualTo("BANK_FEES_AND_INTEREST");
        assertThat(overridden.get("group").get("code").asString()).isEqualTo("FINANCIAL");
        assertThat(get(customer, "/transactions/" + debit.transactionId())).isEqualTo(overridden);
        assertThat(get(customer, "/transactions").get("items").get(0)).isEqualTo(overridden);
        JsonNode groups = get(customer, SPEND_PATHS.getFirst()).get("currencies").get(0).get("groups");
        assertThat(groups).hasSize(1);
        assertThat(groups.get(0).get("code").asString()).isEqualTo("FINANCIAL");
        assertThat(groups.get(0).get("categories").get(0).get("code").asString()).isEqualTo("BANK_FEES_AND_INTEREST");
        assertThat(groups.get(0).get("total").asString()).isEqualTo("40.00");
        assertThat(get(customer, "/aggregates/cash-flow?" + NOVEMBER + "&granularity=day")).hasToString(cashFlow);
    }

    @Test
    void aPendingDebitOverriddenMovesFromAwaitingCategorisationIntoTheCategory() throws Exception {
        UUID customer = UUID.randomUUID();
        ReadTransaction pending = ingest(customer, "7.5");
        assertSpend(customer, "0.00", "7.50");

        JsonNode overridden = ok(override(customer, pending.transactionId(), "UTILITIES"));

        assertThat(overridden.get("categorisationStatus").asString()).isEqualTo("OVERRIDDEN");
        assertSpend(customer, "7.50", "0.00");
    }

    @Test
    void aDebitOverriddenToTransfersIsInNoSpendTotal() throws Exception {
        UUID customer = UUID.randomUUID();
        categorise(ingest(customer, "3"), "UTILITIES");
        ReadTransaction moved = categorise(ingest(customer, "20"), "UTILITIES");
        assertSpend(customer, "23.00", "0.00");

        ok(override(customer, moved.transactionId(), "TRANSFERS"));

        assertSpend(customer, "3.00", "0.00");
    }

    @Test
    void anotherCodeReplacesTheOverrideAndTheSameCodeAgainChangesNothing() throws Exception {
        UUID customer = UUID.randomUUID();
        UUID id = categorise(ingest(customer, "5"), "UTILITIES").transactionId();
        ok(override(customer, id, "INSURANCE"));
        List<String> first = overrideColumns(id);

        JsonNode again = ok(override(customer, id, "INSURANCE"));

        assertThat(again.get("category").get("code").asString()).isEqualTo("INSURANCE");
        assertThat(overrideColumns(id)).isEqualTo(first);

        JsonNode replaced = ok(override(customer, id, "UNCATEGORISED"));

        assertThat(replaced.get("category").get("code").asString()).isEqualTo("UNCATEGORISED");
        assertThat(replaced.get("group").get("code").asString()).isEqualTo("UNCATEGORISED");
        assertThat(overrideColumns(id)).isNotEqualTo(first);
    }

    @Test
    void noCategorisedEventChangesAnOverriddenTransactionOrItsRollups() throws Exception {
        UUID customer = UUID.randomUUID();
        ReadTransaction ingested = ingest(customer, "9");
        Transition categorised = Transition.categorised(ingested.categorised("UTILITIES", 1));
        applyTransition.apply(categorised);
        ok(override(customer, ingested.transactionId(), "TRANSFERS"));
        String transaction = get(customer, "/transactions/" + ingested.transactionId()).toString();
        List<String> rollups = rollups(customer);

        assertThat(applyTransition.apply(categorised)).isEqualTo(ApplyTransition.Outcome.UNCHANGED);
        for (int version : new int[] {1, 2, 99}) {
            assertThat(applyTransition.apply(Transition.categorised(ingested.categorised("INSURANCE", version))))
                    .isEqualTo(ApplyTransition.Outcome.UNCHANGED);
        }

        assertThat(get(customer, "/transactions/" + ingested.transactionId())).hasToString(transaction);
        assertThat(rollups(customer)).isEqualTo(rollups).containsExactly("TRANSFERS 9.0000");
    }

    @ParameterizedTest
    @ValueSource(strings = {"NOPE", "utilities", " UTILITIES", "(pending)"})
    void aCodeOutsideTheTaxonomyIsUnprocessableAndChangesNothing(String code) throws Exception {
        UUID customer = UUID.randomUUID();
        UUID id = categorise(ingest(customer, "5"), "UTILITIES").transactionId();
        String before = get(customer, "/transactions/" + id).toString();

        HttpResponse<String> response = override(customer, id, code);

        assertProblem(response, 422, "unknown-category");
        assertThat(response.body()).doesNotContain(code.strip());
        assertThat(get(customer, "/transactions/" + id)).hasToString(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}", "{\"categoryCode\":\"\"}", "{\"categoryCode\":\"  \"}", "{\"categoryCode\":1}",
        "{\"categoryCode\":null}", "{\"categoryCode\":[\"UTILITIES\"]}", "[\"UTILITIES\"]", "null", "\"UTILITIES\"",
        "not json"})
    void aMalformedOrEmptyBodyIsABadRequestAndChangesNothing(String body) throws Exception {
        UUID customer = UUID.randomUUID();
        UUID id = ingest(customer, "5").transactionId();

        assertProblem(put(customer, "/transactions/" + id + "/category", body), 400, "bad-request");
        assertThat(get(customer, "/transactions/" + id).get("categorisationStatus").asString()).isEqualTo("PENDING");
    }

    @Test
    void anotherCustomersTransactionIsNotFoundExactlyAsAnUnknownIdAndIsLeftAsItIs() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID theirs = categorise(ingest(owner, "5"), "UTILITIES").transactionId();
        UUID me = UUID.randomUUID();

        HttpResponse<String> other = override(me, theirs, "INSURANCE");
        HttpResponse<String> unknown = override(me, UUID.randomUUID(), "INSURANCE");

        assertProblem(other, 404, "not-found");
        assertProblem(unknown, 404, "not-found");
        assertThat(other.body()).isEqualTo(unknown.body().replace(unknown.uri().getPath(), other.uri().getPath()));
        assertThat(get(owner, "/transactions/" + theirs).get("categorisationStatus").asString())
                .isEqualTo("CATEGORISED");
    }

    @Test
    void aCustomerIdInTheBodyOrQueryHasNoEffect() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID theirs = ingest(owner, "5").transactionId();
        UUID me = UUID.randomUUID();
        UUID mine = ingest(me, "6").transactionId();
        String body = "{\"categoryCode\":\"INSURANCE\",\"customerId\":\"" + owner + "\"}";

        assertProblem(put(me, "/transactions/" + theirs + "/category?customerId=" + owner, body), 404, "not-found");
        JsonNode overridden = ok(put(me, "/transactions/" + mine + "/category?customerId=" + owner, body));

        assertThat(overridden.get("id").asString()).isEqualTo(mine.toString());
        assertThat(get(owner, "/transactions/" + theirs).get("categorisationStatus").asString()).isEqualTo("PENDING");
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "1-1-1-1-1"})
    void anIdThatIsNotAUuidIsABadRequest(String id) throws Exception {
        assertProblem(put(UUID.randomUUID(), "/transactions/" + id + "/category", "{\"categoryCode\":\"UTILITIES\"}"),
                400, "bad-request");
    }

    @Test
    void withoutATokenItIsUnauthenticatedAndABodyThatIsNotJsonIsAnUnsupportedMediaType() throws Exception {
        String path = "/transactions/" + UUID.randomUUID() + "/category";
        HttpRequest.Builder plain = HttpRequest.newBuilder(api.uri(path))
                .PUT(HttpRequest.BodyPublishers.ofString("categoryCode=UTILITIES"));

        assertProblem(api.send(HttpRequest.newBuilder(api.uri(path))
                        .PUT(HttpRequest.BodyPublishers.ofString("{\"categoryCode\":\"UTILITIES\"}")),
                "Content-Type", "application/json"), 401, "unauthenticated");
        assertProblem(api.send(plain, "Content-Type", "text/plain",
                "Authorization", "Bearer " + TOKENS.forCustomer(UUID.randomUUID())), 415, "unsupported-media-type");
    }

    @Test
    void theResponsesConformToTheCommittedDescription() throws Exception {
        OpenApiInteractionValidator validator = OpenApiInteractionValidator
                .createForInlineApiSpecification(Files.readString(ComposeFile.path(OpenApiDocumentIT.COMMITTED)))
                .build();
        UUID customer = UUID.randomUUID();
        UUID id = ingest(customer, "5").transactionId();

        List<HttpResponse<String>> responses = List.of(
                override(customer, id, "INSURANCE"),
                override(customer, UUID.randomUUID(), "INSURANCE"),
                override(customer, id, "NOPE"),
                put(customer, "/transactions/" + id + "/category", "{}"));

        assertThat(responses).extracting(HttpResponse::statusCode).containsExactly(200, 404, 422, 400);
        for (HttpResponse<String> response : responses) {
            String path = response.uri().getPath();
            var report = validator.validateResponse(path, Request.Method.PUT, SimpleResponse.Builder
                    .status(response.statusCode())
                    .withContentType(response.headers().firstValue("Content-Type").orElseThrow())
                    .withBody(response.body())
                    .build());
            assertThat(report.getMessages()).as(path + " " + response.body()).isEmpty();
        }
    }

    // --- Helpers -------------------------------------------------------------------------------

    private static ReadTransaction ingest(UUID customer, String amount) {
        ReadTransaction transaction = ReadTransactions.pending(customer, ReadTransaction.Source.EFT, "ZAR",
                ReadTransaction.Direction.DEBIT, amount, Instant.parse(DAY));
        applyTransition.apply(Transition.ingested(transaction));
        return transaction;
    }

    private static ReadTransaction categorise(ReadTransaction ingested, String category) {
        applyTransition.apply(Transition.categorised(ingested.categorised(category, 1)));
        return ingested;
    }

    private static HttpResponse<String> override(UUID customer, UUID id, String code) throws Exception {
        return put(customer, "/transactions/" + id + "/category", "{\"categoryCode\":\"" + code + "\"}");
    }

    private static HttpResponse<String> put(UUID customer, String path, String body) throws Exception {
        return api.send(HttpRequest.newBuilder(api.uri(path)).PUT(HttpRequest.BodyPublishers.ofString(body)),
                "Content-Type", "application/json", "Authorization", "Bearer " + TOKENS.forCustomer(customer));
    }

    private static JsonNode get(UUID customer, String path) throws Exception {
        return ok(api.get(path, "Authorization", "Bearer " + TOKENS.forCustomer(customer)));
    }

    private static JsonNode ok(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/json"));
        return JsonMapper.shared().readTree(response.body());
    }

    /** Spend and awaiting categorisation of the ZAR block, the same on all three spend endpoints. */
    private static void assertSpend(UUID customer, String spend, String awaiting) throws Exception {
        for (String path : SPEND_PATHS) {
            JsonNode block = get(customer, path).get("currencies").get(0);
            assertThat(block.get("totalSpend").asString()).as(path).isEqualTo(spend);
            assertThat(block.get("awaitingCategorisation").asString()).as(path).isEqualTo(awaiting);
        }
    }

    private static List<String> overrideColumns(UUID id) throws Exception {
        return DATABASE.asAdmin("select category_code || ' ' || categorisation_status || ' ' || overridden_at"
                + " from query.read_transaction where transaction_id = '" + id + "'");
    }

    private static List<String> rollups(UUID customer) throws Exception {
        return DATABASE.asAdmin("select category_code || ' ' || amount from query.daily_rollup"
                + " where customer_id = '" + customer + "' order by 1");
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
