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
 * {@code GET /aggregates/spend/by-category} over HTTP with signed test tokens (Story 4.2).
 * Transactions are written through the use case, so the endpoint reads the rollups the projection
 * keeps, joined to the taxonomy the migrations seeded.
 */
class SpendByCategoryApiIT {

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();
    private static final TestTokens TOKENS = TestTokens.start();
    private static final String PATH = "/aggregates/spend/by-category";
    private static final String NOVEMBER = "from=2026-11-01&to=2026-11-30";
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
    void groupsListTheirCategoriesWithTotalsInDisplayOrderAndTotalSpendSumsTheGroups() throws Exception {
        UUID customer = UUID.randomUUID();
        categorise(ingest(customer, "ZAR", DEBIT, "10.25", "2026-11-02T08:00:00Z"), "UTILITIES");
        categorise(ingest(customer, "ZAR", DEBIT, "5", "2026-11-03T08:00:00Z"), "RENT_AND_PREMISES");
        categorise(ingest(customer, "ZAR", DEBIT, "2", "2026-11-04T08:00:00Z"), "UTILITIES");
        categorise(ingest(customer, "ZAR", DEBIT, "3", "2026-11-05T08:00:00Z"), "STOCK_AND_SUPPLIES");
        // Display order differs from code order here: OPERATING before FINANCIAL, UTILITIES before TELECOMS.
        categorise(ingest(customer, "ZAR", DEBIT, "1", "2026-11-06T08:00:00Z"), "BANK_FEES_AND_INTEREST");
        categorise(ingest(customer, "ZAR", DEBIT, "4", "2026-11-06T09:00:00Z"), "TELECOMS_AND_INTERNET");

        JsonNode body = spend(customer, NOVEMBER);

        assertThat(body.get("from").asString()).isEqualTo("2026-11-01");
        assertThat(body.get("to").asString()).isEqualTo("2026-11-30");
        assertThat(blocks(body)).containsExactly("ZAR spend 25.25 awaiting 0.00");
        assertThat(groups(body, "ZAR")).containsExactly(
                "COST_OF_SALES Cost of sales 3.00 [STOCK_AND_SUPPLIES Stock & supplies 3.00]",
                "OPERATING Operating 21.25 [RENT_AND_PREMISES Rent & premises 5.00, UTILITIES Utilities 12.25, "
                        + "TELECOMS_AND_INTERNET Telecoms & internet 4.00]",
                "FINANCIAL Financial 1.00 [BANK_FEES_AND_INTEREST Bank fees & interest 1.00]");
    }

    @Test
    void creditsAndTransfersAreInNoFigureAndUncategorisedCountsTowardSpend() throws Exception {
        UUID customer = UUID.randomUUID();
        categorise(ingest(customer, "ZAR", CREDIT, "100", "2026-11-02T08:00:00Z"), "SALES_REVENUE");
        categorise(ingest(customer, "ZAR", DEBIT, "20", "2026-11-02T09:00:00Z"), "TRANSFERS");
        categorise(ingest(customer, "ZAR", DEBIT, "4", "2026-11-02T10:00:00Z"), "UNCATEGORISED");
        // TRANSFERS is excluded, not its group: the other category of MOVEMENTS still counts.
        categorise(ingest(customer, "ZAR", DEBIT, "6", "2026-11-02T11:00:00Z"), "CASH_WITHDRAWALS_AND_DEPOSITS");

        JsonNode body = spend(customer, NOVEMBER);

        assertThat(blocks(body)).containsExactly("ZAR spend 10.00 awaiting 0.00");
        assertThat(groups(body, "ZAR")).containsExactly(
                "MOVEMENTS Movements 6.00 [CASH_WITHDRAWALS_AND_DEPOSITS Cash withdrawals & deposits 6.00]",
                "UNCATEGORISED Uncategorised 4.00 [UNCATEGORISED Uncategorised 4.00]");
    }

    @Test
    void onlyCreditsOrTransfersGiveNoBlock() throws Exception {
        UUID customer = UUID.randomUUID();
        ingest(customer, "ZAR", CREDIT, "100", "2026-11-02T08:00:00Z");
        categorise(ingest(customer, "USD", DEBIT, "20", "2026-11-02T09:00:00Z"), "TRANSFERS");

        assertThat(spend(customer, NOVEMBER).get("currencies").isEmpty()).isTrue();
    }

    @Test
    void aPendingDebitIsAwaitingCategorisationUntilCategorisedThenMovesToItsCategoryAndGroup() throws Exception {
        UUID customer = UUID.randomUUID();
        categorise(ingest(customer, "ZAR", DEBIT, "1", "2026-11-02T08:00:00Z"), "UTILITIES");
        ReadTransaction utilities = ingest(customer, "ZAR", DEBIT, "7", "2026-11-03T08:00:00Z");
        ReadTransaction transfer = ingest(customer, "ZAR", DEBIT, "9", "2026-11-04T08:00:00Z");
        ingest(customer, "ZAR", CREDIT, "50", "2026-11-04T09:00:00Z");

        JsonNode before = spend(customer, NOVEMBER);
        assertThat(blocks(before)).containsExactly("ZAR spend 1.00 awaiting 16.00");
        assertThat(groups(before, "ZAR")).containsExactly("OPERATING Operating 1.00 [UTILITIES Utilities 1.00]");

        categorise(utilities, "UTILITIES");
        categorise(transfer, "TRANSFERS");

        JsonNode after = spend(customer, NOVEMBER);
        assertThat(blocks(after)).containsExactly("ZAR spend 8.00 awaiting 0.00");
        assertThat(groups(after, "ZAR")).containsExactly("OPERATING Operating 8.00 [UTILITIES Utilities 8.00]");
    }

    @Test
    void anOverriddenDebitCountsUnderTheCategoryTheCustomerChoseAndALaterCategorisationDoesNotMoveIt()
            throws Exception {
        UUID customer = UUID.randomUUID();
        ReadTransaction outOfTransfers = categorise(ingest(customer, "ZAR", DEBIT, "12", "2026-11-02T08:00:00Z"),
                "TRANSFERS");
        ReadTransaction intoTransfers = categorise(ingest(customer, "ZAR", DEBIT, "30", "2026-11-03T08:00:00Z"),
                "UTILITIES");
        ReadTransaction pending = ingest(customer, "ZAR", DEBIT, "4", "2026-11-04T08:00:00Z");
        assertThat(blocks(spend(customer, NOVEMBER))).containsExactly("ZAR spend 30.00 awaiting 4.00");

        override(outOfTransfers, "INSURANCE");
        override(intoTransfers, "TRANSFERS");
        override(pending, "UTILITIES");
        categorise(outOfTransfers, "TRANSFERS");
        applyTransition.apply(Transition.categorised(pending.categorised("RENT_AND_PREMISES", 2)));

        JsonNode body = spend(customer, NOVEMBER);
        assertThat(blocks(body)).containsExactly("ZAR spend 16.00 awaiting 0.00");
        assertThat(groups(body, "ZAR")).containsExactly(
                "OPERATING Operating 16.00 [UTILITIES Utilities 4.00, INSURANCE Insurance 12.00]");
    }

    @Test
    void eachCurrencyHasItsOwnBlockAndNoFigureAddsCurrencies() throws Exception {
        UUID customer = UUID.randomUUID();
        categorise(ingest(customer, "ZAR", DEBIT, "40", "2026-11-02T08:00:00Z"), "UTILITIES");
        categorise(ingest(customer, "USD", DEBIT, "2.5", "2026-11-02T08:00:00Z"), "UTILITIES");
        ingest(customer, "USD", DEBIT, "1", "2026-11-03T08:00:00Z");

        JsonNode body = spend(customer, NOVEMBER);

        assertThat(blocks(body)).containsExactly("USD spend 2.50 awaiting 1.00", "ZAR spend 40.00 awaiting 0.00");
        assertThat(groups(body, "USD")).containsExactly("OPERATING Operating 2.50 [UTILITIES Utilities 2.50]");
        assertThat(groups(body, "ZAR")).containsExactly("OPERATING Operating 40.00 [UTILITIES Utilities 40.00]");
    }

    @Test
    void onlyTheRangeCountsReadAsJohannesburgBusinessDates() throws Exception {
        UUID customer = UUID.randomUUID();
        // 22:30 UTC on 31 October is 00:30 on 1 November in Johannesburg; 22:30 UTC on 30 November is 1 December.
        categorise(ingest(customer, "ZAR", DEBIT, "6", "2026-10-31T22:30:00Z"), "UTILITIES");
        categorise(ingest(customer, "ZAR", DEBIT, "8", "2026-11-30T22:30:00Z"), "UTILITIES");
        categorise(ingest(customer, "ZAR", DEBIT, "9", "2026-10-31T21:59:59Z"), "UTILITIES");
        // 21:59:59 UTC on 30 November is the last second of 30 November in Johannesburg.
        categorise(ingest(customer, "ZAR", DEBIT, "0.5", "2026-11-30T21:59:59Z"), "UTILITIES");

        assertThat(blocks(spend(customer, NOVEMBER))).containsExactly("ZAR spend 6.50 awaiting 0.00");
    }

    @Test
    void aCurrencyWithOnlyDebitsAwaitingCategorisationHasABlockWithZeroSpendAndNoGroup() throws Exception {
        UUID customer = UUID.randomUUID();
        ingest(customer, "EUR", DEBIT, "5", "2026-11-02T08:00:00Z");

        JsonNode body = spend(customer, NOVEMBER);

        assertThat(blocks(body)).containsExactly("EUR spend 0.00 awaiting 5.00");
        assertThat(body.get("currencies").get(0).get("groups").isArray()).isTrue();
        assertThat(body.get("currencies").get(0).get("groups").isEmpty()).isTrue();
    }

    @Test
    void eachCustomerReceivesTotalsFromTheirOwnTransactionsOnly() throws Exception {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        categorise(ingest(a, "ZAR", DEBIT, "10", "2026-11-05T08:00:00Z"), "UTILITIES");
        categorise(ingest(b, "ZAR", DEBIT, "99", "2026-11-05T08:00:00Z"), "UTILITIES");

        String range = NOVEMBER + "&customerId=" + b;
        assertThat(blocks(spend(a, range))).containsExactly("ZAR spend 10.00 awaiting 0.00");
        assertThat(blocks(spend(b, range))).containsExactly("ZAR spend 99.00 awaiting 0.00");
        assertThat(spend(UUID.randomUUID(), range).get("currencies").isEmpty()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"from=2026-11-17&to=2026-11-17", "from=2026-01-01&to=2027-01-01"})
    void aSingleDayAndThreeHundredAndSixtySixDaysAreAccepted(String query) throws Exception {
        UUID customer = UUID.randomUUID();
        categorise(ingest(customer, "ZAR", DEBIT, "3", "2026-11-17T08:00:00Z"), "UTILITIES");

        assertThat(blocks(spend(customer, query))).containsExactly("ZAR spend 3.00 awaiting 0.00");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "to=2026-11-17",
        "from=2026-11-17",
        "from=&to=2026-11-17",
        "from=2026-13-01&to=2026-11-17",
        "from=17-11-2026&to=2026-11-17",
        "from=2026-11-18&to=2026-11-17",
        "from=2026-01-01&to=2027-01-02",
        "from=2026-11-17&to=%2B10000-01-01"
    })
    void aMissingOrMalformedDateOrAReversedOrTooLongRangeIsInvalid(String query) throws Exception {
        HttpResponse<String> response = api.get(PATH + "?" + query, bearer(TOKENS.forCustomer(UUID.randomUUID())));

        assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
        assertThat(JsonMapper.shared().readTree(response.body()).get("type").asString())
                .isEqualTo("urn:txagg:problem:invalid-parameter");
    }

    @Test
    void withoutATokenItIsUnauthenticated() throws Exception {
        assertThat(api.get(PATH + "?" + NOVEMBER).statusCode()).isEqualTo(401);
    }

    @Test
    void theResponseAndAProblemConformToTheCommittedDescription() throws Exception {
        OpenApiInteractionValidator validator = OpenApiInteractionValidator
                .createForInlineApiSpecification(Files.readString(ComposeFile.path(OpenApiDocumentIT.COMMITTED)))
                .build();
        UUID customer = UUID.randomUUID();
        categorise(ingest(customer, "ZAR", DEBIT, "8.75", "2026-11-08T08:00:00Z"), "UTILITIES");
        ingest(customer, "ZAR", DEBIT, "1", "2026-11-09T08:00:00Z");
        String token = TOKENS.forCustomer(customer);

        HttpResponse<String> spend = api.get(PATH + "?" + NOVEMBER, bearer(token));
        HttpResponse<String> problem = api.get(PATH + "?from=2026-11-30&to=2026-11-01", bearer(token));

        assertThat(spend.statusCode()).isEqualTo(200);
        for (HttpResponse<String> response : List.of(spend, problem)) {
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

    private static ReadTransaction categorise(ReadTransaction ingested, String category) {
        applyTransition.apply(Transition.categorised(ingested.categorised(category, 1)));
        return ingested;
    }

    private static void override(ReadTransaction ingested, String category) {
        applyTransition.apply(Transition.overridden(
                ingested.transactionId(), ingested.customerId(), category, Instant.parse("2026-11-21T08:00:00Z")));
    }

    private static JsonNode spend(UUID customer, String query) throws Exception {
        HttpResponse<String> response = api.get(PATH + "?" + query, bearer(TOKENS.forCustomer(customer)));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JsonMapper.shared().readTree(response.body());
    }

    private static List<String> blocks(JsonNode body) {
        List<String> blocks = new ArrayList<>();
        body.get("currencies").forEach(block -> blocks.add(block.get("currency").asString()
                + " spend " + block.get("totalSpend").asString()
                + " awaiting " + block.get("awaitingCategorisation").asString()));
        return blocks;
    }

    private static List<String> groups(JsonNode body, String currency) {
        List<String> groups = new ArrayList<>();
        body.get("currencies").forEach(block -> {
            if (block.get("currency").asString().equals(currency)) {
                block.get("groups").forEach(group -> {
                    List<String> categories = new ArrayList<>();
                    group.get("categories").forEach(category -> categories.add(line(category)));
                    groups.add(line(group) + " " + categories);
                });
            }
        });
        return groups;
    }

    private static String line(JsonNode node) {
        return node.get("code").asString() + " " + node.get("name").asString() + " " + node.get("total").asString();
    }

    private static String[] bearer(String token) {
        return new String[] {"Authorization", "Bearer " + token};
    }
}
