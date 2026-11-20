package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.percyvalmasuku.txagg.query.application.ApplyTransition;
import com.percyvalmasuku.txagg.query.application.Transition;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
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
 * {@code GET /aggregates/cash-flow} over HTTP with signed test tokens (Story 4.1). Transactions are
 * written through the use case, so the endpoint reads the rollups the projection keeps.
 */
class CashFlowApiIT {

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();
    private static final TestTokens TOKENS = TestTokens.start();
    private static final String PATH = "/aggregates/cash-flow";
    private static final ReadTransaction.Direction CREDIT = ReadTransaction.Direction.CREDIT;
    private static final ReadTransaction.Direction DEBIT = ReadTransaction.Direction.DEBIT;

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
    void everyTransactionCountsPerCurrencyAndEveryDayIsListedWithZerosForEmptyOnes() throws Exception {
        UUID customer = UUID.randomUUID();
        ingest(customer, "ZAR", CREDIT, "100", "2026-11-02T08:00:00Z");
        categorise(ingest(customer, "ZAR", DEBIT, "30.5", "2026-11-02T09:00:00Z"), "UTILITIES");
        categorise(ingest(customer, "ZAR", DEBIT, "20", "2026-11-04T09:00:00Z"), "TRANSFERS");
        ingest(customer, "USD", CREDIT, "5.25", "2026-11-03T09:00:00Z");

        JsonNode body = cashFlow(customer, "from=2026-11-02&to=2026-11-04&granularity=day");

        assertThat(body.get("from").asString()).isEqualTo("2026-11-02");
        assertThat(body.get("to").asString()).isEqualTo("2026-11-04");
        assertThat(body.get("granularity").asString()).isEqualTo("day");
        assertThat(blocks(body)).containsExactly(
                "USD in 5.25 out 0.00 net 5.25",
                "ZAR in 100.00 out 50.50 net 49.50");
        assertThat(periods(body, "ZAR")).containsExactly(
                "2026-11-02..2026-11-02 in 100.00 out 30.50 net 69.50",
                "2026-11-03..2026-11-03 in 0.00 out 0.00 net 0.00",
                "2026-11-04..2026-11-04 in 0.00 out 20.00 net -20.00");
        assertThat(periods(body, "USD")).containsExactly(
                "2026-11-02..2026-11-02 in 0.00 out 0.00 net 0.00",
                "2026-11-03..2026-11-03 in 5.25 out 0.00 net 5.25",
                "2026-11-04..2026-11-04 in 0.00 out 0.00 net 0.00");
    }

    @Test
    void aTransactionAtOneInTheMorningInJohannesburgCountsTowardThatDateNotTheUtcDateBefore() throws Exception {
        UUID customer = UUID.randomUUID();
        // 23:00 UTC on the 16th is 01:00 on the 17th in Johannesburg.
        ingest(customer, "ZAR", DEBIT, "12", "2026-11-16T23:00:00Z");

        JsonNode body = cashFlow(customer, "from=2026-11-16&to=2026-11-17&granularity=day");

        assertThat(periods(body, "ZAR")).containsExactly(
                "2026-11-16..2026-11-16 in 0.00 out 0.00 net 0.00",
                "2026-11-17..2026-11-17 in 0.00 out 12.00 net -12.00");
    }

    @Test
    void weeksAndMonthsCutByTheRangeCarryTheirActualStartAndEnd() throws Exception {
        UUID customer = UUID.randomUUID();
        ingest(customer, "ZAR", CREDIT, "1", "2026-11-10T08:00:00Z");

        assertThat(periods(cashFlow(customer, "from=2026-11-04&to=2026-11-17&granularity=week"), "ZAR"))
                .containsExactly(
                        "2026-11-04..2026-11-08 in 0.00 out 0.00 net 0.00",
                        "2026-11-09..2026-11-15 in 1.00 out 0.00 net 1.00",
                        "2026-11-16..2026-11-17 in 0.00 out 0.00 net 0.00");
        assertThat(periods(cashFlow(customer, "from=2026-10-15&to=2026-12-10&granularity=month"), "ZAR"))
                .containsExactly(
                        "2026-10-15..2026-10-31 in 0.00 out 0.00 net 0.00",
                        "2026-11-01..2026-11-30 in 1.00 out 0.00 net 1.00",
                        "2026-12-01..2026-12-10 in 0.00 out 0.00 net 0.00");
    }

    @Test
    void eachCustomerReceivesTotalsFromTheirOwnTransactionsOnly() throws Exception {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        ingest(a, "ZAR", CREDIT, "10", "2026-11-05T08:00:00Z");
        ingest(b, "ZAR", CREDIT, "99", "2026-11-05T08:00:00Z");

        String range = "from=2026-11-05&to=2026-11-05&granularity=day&customerId=" + b;
        assertThat(blocks(cashFlow(a, range))).containsExactly("ZAR in 10.00 out 0.00 net 10.00");
        assertThat(blocks(cashFlow(b, range))).containsExactly("ZAR in 99.00 out 0.00 net 99.00");
        assertThat(cashFlow(c, range).get("currencies").isEmpty()).as("no transactions, no block").isTrue();
    }

    @Test
    void aLateTransactionForAPastDayIsInThatDaysTotalsOnTheNextRead() throws Exception {
        UUID customer = UUID.randomUUID();
        ingest(customer, "ZAR", DEBIT, "40", "2026-11-06T08:00:00Z");
        String range = "from=2026-11-06&to=2026-11-06&granularity=day";
        assertThat(blocks(cashFlow(customer, range))).containsExactly("ZAR in 0.00 out 40.00 net -40.00");

        ingest(customer, "ZAR", DEBIT, "2", "2026-11-06T21:59:59Z");

        assertThat(blocks(cashFlow(customer, range))).containsExactly("ZAR in 0.00 out 42.00 net -42.00");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "from=2026-11-17&to=2026-11-17&granularity=week", // a single day
        "from=2026-01-01&to=2027-01-01&granularity=day" // 366 days counted inclusively
    })
    void aSingleDayAndThreeHundredAndSixtySixDaysAreAccepted(String query) throws Exception {
        UUID customer = UUID.randomUUID();
        ingest(customer, "ZAR", CREDIT, "3", "2026-11-17T08:00:00Z");

        assertThat(blocks(cashFlow(customer, query))).containsExactly("ZAR in 3.00 out 0.00 net 3.00");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "to=2026-11-17&granularity=day",
        "from=2026-11-17&granularity=day",
        "from=2026-11-17&to=2026-11-17",
        "from=&to=2026-11-17&granularity=day",
        "from=2026-13-01&to=2026-11-17&granularity=day",
        "from=17-11-2026&to=2026-11-17&granularity=day",
        "from=2026-11-18&to=2026-11-17&granularity=day",
        "from=2026-01-01&to=2027-01-02&granularity=day",
        "from=2026-11-17&to=2026-11-17&granularity=year",
        "from=%2B999999999-12-31&to=%2B999999999-12-31&granularity=day", // LocalDate.MAX
        "from=2026-11-17&to=%2B10000-01-01&granularity=day",
        "from=-5000-01-01&to=-5000-01-01&granularity=day",
        "from=2026-11-17&to=2026-11-17&granularity=DAY"
    })
    void aMissingOrMalformedDateAReversedOrTooLongRangeOrAnUnknownGranularityIsInvalid(String query)
            throws Exception {
        HttpResponse<String> response = api.get(PATH + "?" + query, bearer(TOKENS.forCustomer(UUID.randomUUID())));

        assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
        assertThat(JsonMapper.shared().readTree(response.body()).get("type").asString())
                .isEqualTo("urn:txagg:problem:invalid-parameter");
    }

    @Test
    void withoutATokenItIsUnauthenticated() throws Exception {
        assertThat(api.get(PATH + "?from=2026-11-17&to=2026-11-17&granularity=day").statusCode()).isEqualTo(401);
    }

    @Test
    void theResponseAndAProblemConformToTheCommittedDescription() throws Exception {
        OpenApiInteractionValidator validator = OpenApiInteractionValidator
                .createForInlineApiSpecification(Files.readString(ComposeFile.path(OpenApiDocumentIT.COMMITTED)))
                .build();
        UUID customer = UUID.randomUUID();
        ingest(customer, "ZAR", DEBIT, "8.75", "2026-11-08T08:00:00Z");
        String token = TOKENS.forCustomer(customer);

        HttpResponse<String> flow = api.get(PATH + "?from=2026-11-01&to=2026-11-30&granularity=week", bearer(token));
        HttpResponse<String> problem = api.get(PATH + "?from=2026-11-30&to=2026-11-01&granularity=week",
                bearer(token));

        assertThat(flow.statusCode()).isEqualTo(200);
        for (HttpResponse<String> response : List.of(flow, problem)) {
            String contentType = response.headers().firstValue("Content-Type").orElseThrow();
            assertThat(validator.validateResponse(PATH, Request.Method.GET, SimpleResponse.Builder
                                    .status(response.statusCode())
                                    .withContentType(contentType)
                                    .withBody(response.body())
                                    .build())
                            .getMessages())
                    .as(response.body())
                    .isEmpty();
        }
    }

    private static ReadTransaction ingest(
            UUID customer, String currency, ReadTransaction.Direction direction, String amount, String at) {
        ReadTransaction transaction = ReadTransactions.pending(
                customer, ReadTransaction.Source.EFT, currency, direction, amount, Instant.parse(at));
        applyTransition.apply(Transition.ingested(transaction));
        return transaction;
    }

    private static void categorise(ReadTransaction ingested, String category) {
        applyTransition.apply(Transition.categorised(ingested.categorised(category, 1)));
    }

    private static JsonNode cashFlow(UUID customer, String query) throws Exception {
        HttpResponse<String> response = api.get(PATH + "?" + query, bearer(TOKENS.forCustomer(customer)));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JsonMapper.shared().readTree(response.body());
    }

    private static List<String> blocks(JsonNode body) {
        List<String> blocks = new ArrayList<>();
        body.get("currencies").forEach(block -> blocks.add(block.get("currency").asString() + " " + flow(block)));
        return blocks;
    }

    private static List<String> periods(JsonNode body, String currency) {
        List<String> periods = new ArrayList<>();
        body.get("currencies").forEach(block -> {
            if (block.get("currency").asString().equals(currency)) {
                block.get("periods").forEach(period -> periods.add(period.get("start").asString() + ".."
                        + period.get("end").asString() + " " + flow(period)));
            }
        });
        return periods;
    }

    private static String flow(JsonNode node) {
        return "in " + node.get("inflow").asString() + " out " + node.get("outflow").asString()
                + " net " + node.get("net").asString();
    }

    private static String[] bearer(String token) {
        return new String[] {"Authorization", "Bearer " + token};
    }
}
