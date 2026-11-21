package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleRequest;
import com.atlassian.oai.validator.model.SimpleResponse;
import java.math.BigDecimal;
import java.net.URLDecoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The filters of {@code GET /transactions} (Story 5.2) over HTTP with signed test tokens, against a
 * seeded set of one customer, with matching rows of another customer beside it: each filter alone,
 * several combined, pagination under a filter, a cursor reused with other filters, every refusal,
 * and conformance to the committed description.
 */
class TransactionFiltersApiIT {

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();
    private static final TestTokens TOKENS = TestTokens.start();
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Africa/Johannesburg");
    private static final String PROBLEM_JSON = "application/problem+json";
    private static final String COLUMNS = "transaction_id, customer_id, source, source_txn_id, amount, currency,"
            + " direction, transacted_at, business_date, description, mcc, masked_card_ref, category_code,"
            + " categorisation_status, ruleset_version, overridden_at";

    /** The seeded transactions of {@link #customer}; the other customer has copies of them. */
    private static final List<Seed> SEEDED = List.of(
            // 01:30 SAST: business date 2026-11-10, though the UTC date is 2026-11-09.
            new Seed("CARD", "DEBIT", "100.0000", "2026-11-09T23:30:00Z", "CATEGORISED", "RENT_AND_PREMISES",
                    "OPERATING"),
            new Seed("EFT", "CREDIT", "2500.0000", "2026-11-10T10:00:00Z", "CATEGORISED", "SALES_REVENUE", "INCOME"),
            new Seed("EFT", "DEBIT", "99.9900", "2026-11-08T10:00:00Z", "CATEGORISED", "UTILITIES", "OPERATING"),
            // 23:59 SAST on 2026-11-11.
            new Seed("POS", "DEBIT", "450.5000", "2026-11-11T21:59:00Z", "PENDING", null, null),
            // 00:00 SAST on 2026-11-12.
            new Seed("CASH_VOUCHER", "CREDIT", "50.0000", "2026-11-11T22:00:00Z", "CATEGORISED", "UNCATEGORISED",
                    "UNCATEGORISED"),
            new Seed("CARD", "DEBIT", "1000.0000", "2026-11-12T08:00:00Z", "OVERRIDDEN", "TRANSFERS", "MOVEMENTS"),
            new Seed("EFT", "DEBIT", "100.0000", "2026-11-07T08:00:00Z", "CATEGORISED", "RENT_AND_PREMISES",
                    "OPERATING"),
            new Seed("EFT", "DEBIT", "0.0100", "2026-11-12T09:00:00Z", "PENDING", null, null));

    private static ApiContext api;
    private static UUID customer;
    private static List<Row> rows;

    @BeforeAll
    static void start() throws Exception {
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.putAll(TOKENS.properties());
        api = ApiContext.start(properties);
        customer = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        rows = new ArrayList<>();
        for (Seed seed : SEEDED) {
            rows.add(new Row(insert(customer, seed), seed));
            insert(other, seed);
        }
    }

    @AfterAll
    static void stop() {
        if (api != null) {
            api.close();
        }
        TOKENS.close();
    }

    // --- Each filter alone, and combined --------------------------------------------------------

    static Stream<Arguments> filters() {
        return Stream.of(
                filter("source=EFT", seed -> seed.source().equals("EFT")),
                filter("source=CASH_VOUCHER", seed -> seed.source().equals("CASH_VOUCHER")),
                filter("direction=CREDIT", seed -> seed.direction().equals("CREDIT")),
                filter("direction=DEBIT", seed -> seed.direction().equals("DEBIT")),
                filter("status=PENDING", seed -> seed.status().equals("PENDING")),
                filter("status=CATEGORISED", seed -> seed.status().equals("CATEGORISED")),
                filter("status=OVERRIDDEN", seed -> seed.status().equals("OVERRIDDEN")),
                filter("categoryCode=RENT_AND_PREMISES", seed -> "RENT_AND_PREMISES".equals(seed.category())),
                filter("categoryCode=UNCATEGORISED", seed -> "UNCATEGORISED".equals(seed.category())),
                filter("categoryCode=PAYROLL_AND_WAGES", seed -> false),
                filter("groupCode=OPERATING", seed -> "OPERATING".equals(seed.group())),
                filter("groupCode=MOVEMENTS", seed -> "MOVEMENTS".equals(seed.group())),
                filter("from=2026-11-10", seed -> !seed.businessDate().isBefore(LocalDate.parse("2026-11-10"))),
                filter("to=2026-11-09", seed -> !seed.businessDate().isAfter(LocalDate.parse("2026-11-09"))),
                filter("from=2026-11-11&to=2026-11-11", seed -> seed.businessDate().equals(LocalDate.parse("2026-11-11"))),
                filter("minAmount=100", seed -> seed.amount().compareTo(new BigDecimal("100")) >= 0),
                filter("maxAmount=100.00", seed -> seed.amount().compareTo(new BigDecimal("100")) <= 0),
                filter("minAmount=0.01&maxAmount=0.01", seed -> seed.amount().compareTo(new BigDecimal("0.01")) == 0),
                filter("minAmount=99.99&maxAmount=450.5",
                        seed -> seed.amount().compareTo(new BigDecimal("99.99")) >= 0
                                && seed.amount().compareTo(new BigDecimal("450.5")) <= 0),
                filter("direction=DEBIT&minAmount=100&from=2026-11-08&to=2026-11-12",
                        seed -> seed.direction().equals("DEBIT")
                                && seed.amount().compareTo(new BigDecimal("100")) >= 0
                                && !seed.businessDate().isBefore(LocalDate.parse("2026-11-08"))
                                && !seed.businessDate().isAfter(LocalDate.parse("2026-11-12"))),
                filter("source=EFT&direction=DEBIT&status=CATEGORISED&groupCode=OPERATING",
                        seed -> seed.source().equals("EFT") && seed.direction().equals("DEBIT")
                                && seed.status().equals("CATEGORISED") && "OPERATING".equals(seed.group())),
                filter("groupCode=OPERATING&categoryCode=UTILITIES", seed -> "UTILITIES".equals(seed.category())),
                filter("source=POS&status=CATEGORISED", seed -> false));
    }

    private static Arguments filter(String query, Predicate<Seed> matches) {
        return Arguments.of(query, matches);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("filters")
    void returnsExactlyTheMatchingTransactionsOfTheCustomerInTheUsualOrder(String query, Predicate<Seed> matches)
            throws Exception {
        List<UUID> expected = rows.stream()
                .filter(row -> matches.test(row.seed()))
                .sorted(NEWEST_FIRST)
                .map(Row::id)
                .toList();

        JsonNode page = json(api.get("/transactions?" + query, bearer(customer)));

        assertThat(ids(page)).containsExactlyElementsOf(expected);
        assertThat(page.get("nextCursor").isNull()).isTrue();
    }

    @Test
    void aTransactionIsFilteredByItsJohannesburgBusinessDateNotItsUtcDate() throws Exception {
        JsonNode page = json(api.get("/transactions?from=2026-11-10&to=2026-11-10", bearer(customer)));

        assertThat(ids(page)).contains(rows.getFirst().id());
        assertThat(ids(json(api.get("/transactions?to=2026-11-09", bearer(customer)))))
                .doesNotContain(rows.getFirst().id());
    }

    @ParameterizedTest
    @CsvSource({"groupCode=OPERATING&categoryCode=SALES_REVENUE", "status=PENDING&categoryCode=RENT_AND_PREMISES",
        "status=PENDING&groupCode=OPERATING", "from=2030-01-01", "minAmount=999999999999999.9999"})
    void filtersThatNothingSatisfiesGiveAnEmptyPageNotAnError(String query) throws Exception {
        HttpResponse<String> response = api.get("/transactions?" + query, bearer(customer));

        assertThat(json(response)).hasToString("{\"items\":[],\"nextCursor\":null}");
    }

    @Test
    void headersNamedLikeFiltersAreNotFilters() throws Exception {
        List<UUID> all = rows.stream().sorted(NEWEST_FIRST).map(Row::id).toList();

        HttpResponse<String> response = api.get("/transactions", "Authorization", "Bearer " + TOKENS.forCustomer(customer),
                "Source", "bogus", "Status", "bogus", "To", "1999-01-01");

        assertThat(ids(json(response))).containsExactlyElementsOf(all);
    }

    @Test
    void anotherCustomersMatchingRowsAreNeverReturned() throws Exception {
        UUID stranger = UUID.randomUUID();

        JsonNode own = json(api.get("/transactions?source=EFT&customerId=" + customer, bearer(stranger)));

        assertThat(own.get("items").size()).isZero();
    }

    // --- Pagination under a filter --------------------------------------------------------------

    @Test
    void pagingUnderAFilterReturnsEveryMatchOnceInOrder() throws Exception {
        UUID paged = UUID.randomUUID();
        List<Row> matches = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            Instant at = Instant.parse("2026-11-10T08:00:00Z").plusSeconds(60L * i);
            Seed eft = new Seed("EFT", "DEBIT", "10.0000", at.toString(), "PENDING", null, null);
            matches.add(new Row(insert(paged, eft), eft));
            insert(paged, new Seed("CARD", "DEBIT", "10.0000", at.plusSeconds(30).toString(), "PENDING", null, null));
        }
        List<UUID> expected = matches.stream().sorted(NEWEST_FIRST).map(Row::id).toList();

        List<Integer> sizes = new ArrayList<>();
        List<UUID> seen = new ArrayList<>();
        String cursor = null;
        do {
            JsonNode page = json(api.get("/transactions?source=EFT&limit=3" + (cursor == null ? "" : "&cursor=" + cursor),
                    bearer(paged)));
            sizes.add(page.get("items").size());
            seen.addAll(ids(page));
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asString();
        } while (cursor != null);

        assertThat(sizes).containsExactly(3, 3, 1);
        assertThat(seen).containsExactlyElementsOf(expected);
    }

    @Test
    void aCursorFollowsWithTheSameFiltersHoweverTheAmountsAreWritten() throws Exception {
        JsonNode first = json(api.get("/transactions?minAmount=100&limit=1", bearer(customer)));

        HttpResponse<String> next = api.get("/transactions?minAmount=100.0000&limit=1&cursor="
                + first.get("nextCursor").asString(), bearer(customer));

        assertThat(next.statusCode()).as(next.body()).isEqualTo(200);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"source=EFT&", "''", "source=CARD&direction=DEBIT&", "source=CARD&limit=2&"})
    void aCursorSentWithOtherFiltersIsRefusedNamingTheCursor(String otherFilters) throws Exception {
        JsonNode first = json(api.get("/transactions?source=CARD&limit=1", bearer(customer)));
        String cursor = first.get("nextCursor").asString();

        HttpResponse<String> response = api.get("/transactions?" + otherFilters + "cursor=" + cursor, bearer(customer));

        if (otherFilters.contains("limit")) {
            // Only the filters bind a cursor; another page size is fine.
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        } else {
            assertInvalid(response, "cursor");
        }
    }

    // --- Refusals -------------------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "source=card                         | source",
        "source=FAX                          | source",
        "direction=debit                     | direction",
        "status=UNCATEGORISED                | status",
        "categoryCode=NOPE                   | categoryCode",
        "categoryCode=OPERATING              | categoryCode",
        "groupCode=NOPE                      | groupCode",
        "from=2026-13-01                     | from",
        "from=                               | from",
        "to=2026-02-30                       | to",
        "to=                                 | to",
        "minAmount=-1                        | minAmount",
        "minAmount=1e3                       | minAmount",
        "maxAmount=1.23456                   | maxAmount",
        "maxAmount=                          | maxAmount",
        "categoryCode=                       | categoryCode",
        "from=2026-11-11&to=2026-11-10       | from",
        "minAmount=100.01&maxAmount=100      | minAmount",
        "limit=x                             | limit",
        "limit=0                             | limit"
    })
    void aRefusedFilterIsAnInvalidParameterProblemNamingItWithoutItsValue(String query, String parameter)
            throws Exception {
        String value = URLDecoder.decode(query.substring(query.indexOf('=') + 1), StandardCharsets.UTF_8);

        HttpResponse<String> response = api.get("/transactions?" + query, bearer(customer));

        assertInvalid(response, parameter);
        if (!value.isEmpty()) {
            assertThat(problem(response).get("detail").asString()).doesNotContain(value);
        }
    }

    // --- The committed description --------------------------------------------------------------

    @Test
    void aFilteredPageAndARefusalConformToTheCommittedDescription() throws Exception {
        OpenApiInteractionValidator validator = OpenApiInteractionValidator
                .createForInlineApiSpecification(Files.readString(ComposeFile.path(OpenApiDocumentIT.COMMITTED)))
                .build();
        String query = "source=EFT&direction=DEBIT&minAmount=0.01&from=2026-11-01&to=2026-11-30&limit=2";

        HttpResponse<String> page = api.get("/transactions?" + query, bearer(customer));
        HttpResponse<String> refusal = api.get("/transactions?groupCode=NOPE", bearer(customer));

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(refusal.statusCode()).isEqualTo(400);
        for (HttpResponse<String> response : List.of(page, refusal)) {
            SimpleResponse.Builder built = SimpleResponse.Builder.status(response.statusCode())
                    .withContentType(response.headers().firstValue("Content-Type").orElseThrow())
                    .withBody(response.body());
            assertThat(validator.validateResponse("/transactions", Request.Method.GET, built.build()).getMessages())
                    .as(response.body())
                    .isEmpty();
        }
        Request request = SimpleRequest.Builder.get("/transactions")
                .withQueryParam("source", "EFT").withQueryParam("direction", "DEBIT")
                .withQueryParam("minAmount", "0.01").withQueryParam("from", "2026-11-01")
                .withQueryParam("to", "2026-11-30").withQueryParam("limit", "2")
                .withHeader("Authorization", "Bearer x")
                .build();
        assertThat(validator.validateRequest(request).getMessages()).as("the request conforms").isEmpty();
        Request lowerCase = SimpleRequest.Builder.get("/transactions")
                .withQueryParam("source", "card").withHeader("Authorization", "Bearer x").build();
        assertThat(validator.validateRequest(lowerCase).hasErrors()).as("the description lists the values").isTrue();
    }

    // --- Helpers -------------------------------------------------------------------------------

    /** A seeded transaction; its business date is its instant's date in Johannesburg. */
    record Seed(String source, String direction, String amountText, String at, String status, String category,
            String group) {

        Instant transactedAt() {
            return Instant.parse(at);
        }

        LocalDate businessDate() {
            return transactedAt().atZone(BUSINESS_ZONE).toLocalDate();
        }

        BigDecimal amount() {
            return new BigDecimal(amountText);
        }

        @Override
        public String toString() {
            return source + " " + direction + " " + amountText + " " + at + " " + status + " " + category;
        }
    }

    private record Row(UUID id, Seed seed) {}

    private static final Comparator<Row> NEWEST_FIRST = Comparator.comparing((Row row) -> row.seed().transactedAt())
            // PostgreSQL orders uuid by its unsigned bytes, as their text sorts; UUID.compareTo does not.
            .thenComparing(row -> row.id().toString())
            .reversed();

    /** Inserts {@code seed} for {@code owner} as the superuser: the API reads what the projection wrote. */
    private static UUID insert(UUID owner, Seed seed) throws Exception {
        UUID id = UUID.randomUUID();
        boolean card = seed.source().equals("CARD");
        String category = seed.category() == null ? "null" : "'" + seed.category() + "'";
        String ruleset = seed.status().equals("CATEGORISED") ? "1" : "null";
        String overriddenAt = seed.status().equals("OVERRIDDEN") ? "'2026-11-20T08:00:00Z'" : "null";
        DATABASE.asAdmin("insert into query.read_transaction (" + COLUMNS + ") values ('" + id + "', '" + owner
                + "', '" + seed.source() + "', 'S-" + id + "', " + seed.amountText() + ", 'ZAR', '" + seed.direction()
                + "', '" + seed.at() + "', '" + seed.businessDate() + "', 'Synthetic', "
                + (card ? "'5411', '****1234'" : "null, null") + ", " + category + ", '" + seed.status() + "', "
                + ruleset + ", " + overriddenAt + ")");
        return id;
    }

    private static String[] bearer(UUID owner) {
        return new String[] {"Authorization", "Bearer " + TOKENS.forCustomer(owner)};
    }

    private static JsonNode json(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JsonMapper.shared().readTree(response.body());
    }

    private static JsonNode problem(HttpResponse<String> response) {
        return JsonMapper.shared().readTree(response.body());
    }

    private static List<UUID> ids(JsonNode page) {
        List<UUID> ids = new ArrayList<>();
        page.get("items").forEach(item -> ids.add(UUID.fromString(item.get("id").asString())));
        return ids;
    }

    private static void assertInvalid(HttpResponse<String> response, String parameter) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith(PROBLEM_JSON));
        JsonNode problem = problem(response);
        assertThat(problem.get("type").asString()).isEqualTo("urn:txagg:problem:invalid-parameter");
        assertThat(problem.get("parameter").asString()).isEqualTo(parameter);
    }
}
