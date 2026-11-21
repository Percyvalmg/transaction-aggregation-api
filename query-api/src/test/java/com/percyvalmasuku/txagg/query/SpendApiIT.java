package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.percyvalmasuku.txagg.query.application.ApplyTransition;
import com.percyvalmasuku.txagg.query.application.Transition;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.math.BigDecimal;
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
 * {@code GET /aggregates/spend/by-period} and {@code GET /aggregates/spend/by-source} over HTTP
 * with signed test tokens (Story 4.3), checked against {@code GET /aggregates/spend/by-category}
 * (Story 4.2) for the same totals. Transactions are written through the use case, so every endpoint
 * reads the rollups the projection keeps.
 */
class SpendApiIT {

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();
    private static final TestTokens TOKENS = TestTokens.start();
    private static final String BY_PERIOD = "/aggregates/spend/by-period";
    private static final String BY_SOURCE = "/aggregates/spend/by-source";
    private static final String BY_CATEGORY = "/aggregates/spend/by-category";
    private static final ReadTransaction.Direction CREDIT = ReadTransaction.Direction.CREDIT;
    private static final ReadTransaction.Direction DEBIT = ReadTransaction.Direction.DEBIT;
    private static final ReadTransaction.Source CARD = ReadTransaction.Source.CARD;
    private static final ReadTransaction.Source EFT = ReadTransaction.Source.EFT;
    private static final ReadTransaction.Source CASH_VOUCHER = ReadTransaction.Source.CASH_VOUCHER;
    private static final ReadTransaction.Source POS = ReadTransaction.Source.POS;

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
    void spendCountsCategorisedDebitsButNotTransfersOrCreditsAndPendingDebitsAreAwaitingBesideIt() throws Exception {
        UUID customer = UUID.randomUUID();
        categorise(ingest(customer, CARD, "ZAR", DEBIT, "10", "2026-11-02T08:00:00Z"), "UTILITIES");
        categorise(ingest(customer, EFT, "ZAR", DEBIT, "5.25", "2026-11-02T09:00:00Z"), "UNCATEGORISED");
        categorise(ingest(customer, CARD, "ZAR", DEBIT, "7", "2026-11-04T09:00:00Z"), "TRANSFERS");
        ingest(customer, POS, "ZAR", DEBIT, "3", "2026-11-04T10:00:00Z");
        categorise(ingest(customer, CARD, "ZAR", CREDIT, "100", "2026-11-04T11:00:00Z"), "SALES_REVENUE");
        categorise(ingest(customer, CASH_VOUCHER, "USD", DEBIT, "2", "2026-11-03T09:00:00Z"), "INSURANCE");
        ingest(customer, EFT, "EUR", CREDIT, "9", "2026-11-03T09:00:00Z");
        categorise(ingest(customer, EFT, "GBP", DEBIT, "4", "2026-11-03T09:00:00Z"), "TRANSFERS");
        String range = "from=2026-11-02&to=2026-11-04";

        JsonNode byPeriod = get(customer, BY_PERIOD, range + "&granularity=day");
        JsonNode bySource = get(customer, BY_SOURCE, range);
        JsonNode byCategory = get(customer, BY_CATEGORY, range);

        assertThat(byPeriod.get("granularity").asString()).isEqualTo("day");
        assertThat(blocks(byPeriod)).containsExactly("USD 2.00/0.00", "ZAR 15.25/3.00");
        assertThat(blocks(bySource)).as("same totals by source").isEqualTo(blocks(byPeriod));
        assertThat(blocks(byCategory)).as("same totals by category").isEqualTo(blocks(byPeriod));
        assertThat(lines(byPeriod, "ZAR", "periods")).containsExactly(
                "2026-11-02..2026-11-02 15.25/0.00",
                "2026-11-03..2026-11-03 0.00/0.00",
                "2026-11-04..2026-11-04 0.00/3.00");
        assertThat(lines(bySource, "ZAR", "sources")).containsExactly("CARD 10.00/0.00", "EFT 5.25/0.00",
                "POS 0.00/3.00");
        assertThat(lines(bySource, "USD", "sources")).containsExactly("CASH_VOUCHER 2.00/0.00");
        for (String currency : List.of("USD", "ZAR")) {
            assertThat(sum(byPeriod, currency, "periods")).as("period sums %s", currency)
                    .isEqualTo(sum(bySource, currency, "sources"))
                    .isEqualTo(total(byPeriod, currency))
                    .isEqualTo(total(byCategory, currency));
        }
    }

    @Test
    void aPendingDebitThatIsCategorisedMovesFromAwaitingToSpendOrOutOfBothForATransfer() throws Exception {
        UUID customer = UUID.randomUUID();
        ReadTransaction groceries = ingest(customer, CARD, "ZAR", DEBIT, "4", "2026-11-05T08:00:00Z");
        ReadTransaction transfer = ingest(customer, EFT, "ZAR", DEBIT, "6", "2026-11-05T09:00:00Z");
        String range = "from=2026-11-05&to=2026-11-05";
        assertThat(blocks(get(customer, BY_SOURCE, range))).containsExactly("ZAR 0.00/10.00");

        categorise(groceries, "STOCK_AND_SUPPLIES");
        categorise(transfer, "TRANSFERS");

        assertThat(blocks(get(customer, BY_SOURCE, range))).containsExactly("ZAR 4.00/0.00");
        assertThat(lines(get(customer, BY_SOURCE, range), "ZAR", "sources")).containsExactly("CARD 4.00/0.00");
        assertThat(lines(get(customer, BY_PERIOD, range + "&granularity=month"), "ZAR", "periods"))
                .containsExactly("2026-11-05..2026-11-05 4.00/0.00");
    }

    @Test
    void weeksStartOnMondayAndTheWeekAcrossTheYearEndIsOnePeriod() throws Exception {
        UUID customer = UUID.randomUUID();
        categorise(ingest(customer, CARD, "ZAR", DEBIT, "1", "2026-12-31T10:00:00Z"), "UTILITIES");
        categorise(ingest(customer, CARD, "ZAR", DEBIT, "2", "2027-01-01T10:00:00Z"), "UTILITIES");
        categorise(ingest(customer, CARD, "ZAR", DEBIT, "4", "2027-01-05T10:00:00Z"), "UTILITIES");

        assertThat(lines(get(customer, BY_PERIOD, "from=2026-12-24&to=2027-01-05&granularity=week"), "ZAR",
                        "periods"))
                .containsExactly(
                        "2026-12-24..2026-12-27 0.00/0.00",
                        "2026-12-28..2027-01-03 3.00/0.00",
                        "2027-01-04..2027-01-05 4.00/0.00");
        assertThat(lines(get(customer, BY_PERIOD, "from=2026-12-15&to=2027-01-05&granularity=month"), "ZAR",
                        "periods"))
                .containsExactly("2026-12-15..2026-12-31 1.00/0.00", "2027-01-01..2027-01-05 6.00/0.00");
    }

    @Test
    void eachCustomerReceivesSpendFromTheirOwnTransactionsOnly() throws Exception {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        ingest(a, CARD, "ZAR", DEBIT, "10", "2026-11-06T08:00:00Z");
        ingest(b, CARD, "ZAR", DEBIT, "99", "2026-11-06T08:00:00Z");
        String range = "from=2026-11-06&to=2026-11-06&customerId=" + b;

        assertThat(blocks(get(a, BY_SOURCE, range))).containsExactly("ZAR 0.00/10.00");
        assertThat(blocks(get(a, BY_PERIOD, range + "&granularity=day"))).containsExactly("ZAR 0.00/10.00");
        assertThat(get(UUID.randomUUID(), BY_SOURCE, range).get("currencies").isEmpty()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        BY_PERIOD + "?to=2026-11-17&granularity=day",
        BY_PERIOD + "?from=2026-11-17&to=2026-11-17",
        BY_PERIOD + "?from=2026-11-17&granularity=day",
        BY_PERIOD + "?from=2026-11-17&to=2026-11-17&granularity=",
        BY_PERIOD + "?from=2026-11-18&to=2026-11-17&granularity=day",
        BY_PERIOD + "?from=2026-01-01&to=2027-01-02&granularity=week",
        BY_PERIOD + "?from=2026-11-17&to=2026-11-17&granularity=year",
        BY_SOURCE + "?from=2026-11-17",
        BY_SOURCE + "?to=2026-11-17",
        BY_SOURCE + "?from=&to=2026-11-17",
        BY_SOURCE + "?from=17-11-2026&to=2026-11-17",
        BY_SOURCE + "?from=2026-11-18&to=2026-11-17",
        BY_SOURCE + "?from=2026-01-01&to=2027-01-02",
        BY_SOURCE + "?from=2026-11-17&to=%2B10000-01-01"
    })
    void invalidRangeParametersOrAnUnknownGranularityAreAProblem(String pathAndQuery) throws Exception {
        HttpResponse<String> response = api.get(pathAndQuery, bearer(TOKENS.forCustomer(UUID.randomUUID())));

        assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
        assertThat(JsonMapper.shared().readTree(response.body()).get("type").asString())
                .isEqualTo("urn:txagg:problem:invalid-parameter");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        BY_PERIOD + "?from=2026-01-01&to=2027-01-01&granularity=week",
        BY_SOURCE + "?from=2026-11-17&to=2026-11-17"
    })
    void aSingleDayAndThreeHundredAndSixtySixDaysAreAcceptedButNotWithoutAToken(String pathAndQuery)
            throws Exception {
        assertThat(api.get(pathAndQuery, bearer(TOKENS.forCustomer(UUID.randomUUID()))).statusCode())
                .isEqualTo(200);
        assertThat(api.get(pathAndQuery).statusCode()).isEqualTo(401);
    }

    @Test
    void theResponsesAndAProblemConformToTheCommittedDescription() throws Exception {
        OpenApiInteractionValidator validator = OpenApiInteractionValidator
                .createForInlineApiSpecification(Files.readString(ComposeFile.path(OpenApiDocumentIT.COMMITTED)))
                .build();
        UUID customer = UUID.randomUUID();
        categorise(ingest(customer, POS, "ZAR", DEBIT, "8.75", "2026-11-08T08:00:00Z"), "UTILITIES");
        ingest(customer, CARD, "ZAR", DEBIT, "1", "2026-11-09T08:00:00Z");
        String token = TOKENS.forCustomer(customer);

        for (String path : List.of(BY_PERIOD, BY_SOURCE)) {
            String granularity = path.equals(BY_PERIOD) ? "&granularity=week" : "";
            HttpResponse<String> spend = api.get(path + "?from=2026-11-01&to=2026-11-30" + granularity,
                    bearer(token));
            HttpResponse<String> problem = api.get(path + "?from=2026-11-30&to=2026-11-01" + granularity,
                    bearer(token));
            assertThat(spend.statusCode()).isEqualTo(200);
            for (HttpResponse<String> response : List.of(spend, problem)) {
                String contentType = response.headers().firstValue("Content-Type").orElseThrow();
                assertThat(validator.validateResponse(path, Request.Method.GET, SimpleResponse.Builder
                                        .status(response.statusCode())
                                        .withContentType(contentType)
                                        .withBody(response.body())
                                        .build())
                                .getMessages())
                        .as(response.body())
                        .isEmpty();
            }
        }
    }

    private static ReadTransaction ingest(UUID customer, ReadTransaction.Source source, String currency,
            ReadTransaction.Direction direction, String amount, String at) {
        ReadTransaction transaction =
                ReadTransactions.pending(customer, source, currency, direction, amount, Instant.parse(at));
        applyTransition.apply(Transition.ingested(transaction));
        return transaction;
    }

    private static void categorise(ReadTransaction ingested, String category) {
        applyTransition.apply(Transition.categorised(ingested.categorised(category, 1)));
    }

    private static JsonNode get(UUID customer, String path, String query) throws Exception {
        HttpResponse<String> response = api.get(path + "?" + query, bearer(TOKENS.forCustomer(customer)));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JsonMapper.shared().readTree(response.body());
    }

    /** Each block as {@code currency totalSpend/awaitingCategorisation}. */
    private static List<String> blocks(JsonNode body) {
        List<String> blocks = new ArrayList<>();
        body.get("currencies").forEach(block -> blocks.add(block.get("currency").asString() + " "
                + block.get("totalSpend").asString() + "/" + block.get("awaitingCategorisation").asString()));
        return blocks;
    }

    /** The periods or sources of one currency's block, as {@code name spend/awaitingCategorisation}. */
    private static List<String> lines(JsonNode body, String currency, String field) {
        List<String> lines = new ArrayList<>();
        entries(body, currency, field).forEach(entry -> lines.add(name(entry) + " " + entry.get("spend").asString()
                + "/" + entry.get("awaitingCategorisation").asString()));
        return lines;
    }

    /** The sums of spend and of awaiting categorisation over one block's periods or sources. */
    private static List<BigDecimal> sum(JsonNode body, String currency, String field) {
        BigDecimal spend = BigDecimal.ZERO;
        BigDecimal awaiting = BigDecimal.ZERO;
        for (JsonNode entry : entries(body, currency, field)) {
            spend = spend.add(new BigDecimal(entry.get("spend").asString()));
            awaiting = awaiting.add(new BigDecimal(entry.get("awaitingCategorisation").asString()));
        }
        return List.of(spend.stripTrailingZeros(), awaiting.stripTrailingZeros());
    }

    private static List<BigDecimal> total(JsonNode body, String currency) {
        JsonNode block = block(body, currency);
        return List.of(new BigDecimal(block.get("totalSpend").asString()).stripTrailingZeros(),
                new BigDecimal(block.get("awaitingCategorisation").asString()).stripTrailingZeros());
    }

    private static List<JsonNode> entries(JsonNode body, String currency, String field) {
        List<JsonNode> entries = new ArrayList<>();
        block(body, currency).get(field).forEach(entries::add);
        return entries;
    }

    private static JsonNode block(JsonNode body, String currency) {
        for (JsonNode block : body.get("currencies")) {
            if (block.get("currency").asString().equals(currency)) {
                return block;
            }
        }
        throw new AssertionError("no block for " + currency);
    }

    private static String name(JsonNode entry) {
        return entry.has("source")
                ? entry.get("source").asString()
                : entry.get("start").asString() + ".." + entry.get("end").asString();
    }

    private static String[] bearer(String token) {
        return new String[] {"Authorization", "Bearer " + token};
    }
}
