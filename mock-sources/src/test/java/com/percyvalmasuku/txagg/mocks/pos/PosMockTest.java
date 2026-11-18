package com.percyvalmasuku.txagg.mocks.pos;

import static com.percyvalmasuku.txagg.mocks.TestHttp.json;
import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.mocks.RunningMock;
import com.percyvalmasuku.txagg.mocks.TestHttp;
import com.percyvalmasuku.txagg.mocks.config.MockProperties;
import com.percyvalmasuku.txagg.mocks.fixture.DemoCustomers;
import java.math.BigDecimal;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import tools.jackson.databind.JsonNode;

/** The POS endpoint over HTTP: Link pagination, isolation between merchants, refusals and the data. */
@RunningMock
class PosMockTest {

    /** A full card number: 13 to 19 digits, possibly grouped by spaces or dashes. */
    private static final Pattern CARD_NUMBER = Pattern.compile("\\d(?:[ -]?\\d){12,18}");
    private static final Pattern SIGNED_AMOUNT = Pattern.compile("^-?\\d+\\.\\d{2}$");
    private static final Pattern TIMESTAMP = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\+02:00$");

    private static final String SENT_VALUE = "sentinel77231";

    @Value("${local.server.port}")
    private int port;

    private TestHttp http;
    private List<UUID> customers;

    @BeforeEach
    void setUp() {
        http = new TestHttp(port);
        customers = DemoCustomers.load();
    }

    @Test
    void firstPageHoldsTwentySalesAndLinksToTheRest() {
        UUID customer = customers.getFirst();

        HttpResponse<String> first = http.get("/pos/merchants/" + customer + "/sales");

        assertThat(first.statusCode()).isEqualTo(200);
        JsonNode sales = json(first);
        assertThat(sales.isArray()).isTrue();
        assertThat(sales).hasSize(PosController.DEFAULT_PAGE_LIMIT);
        String last = sales.get(PosController.DEFAULT_PAGE_LIMIT - 1).path("saleId").asString();
        assertThat(first.headers().firstValue("Link")).contains(
                "</pos/merchants/" + customer + "/sales?startingAfter=" + last + "&pageLimit=20>; rel=\"next\"");

        HttpResponse<String> rest = http.get(TestHttp.nextLink(first));

        assertThat(rest.statusCode()).isEqualTo(200);
        assertThat(json(rest).size()).isGreaterThanOrEqualTo(PosMock.SEED_RECORDS_PER_CUSTOMER - PosController.DEFAULT_PAGE_LIMIT);
        if (json(rest).size() < PosController.DEFAULT_PAGE_LIMIT) {
            assertThat(rest.headers().firstValue("Link")).isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 7, 20, 25, 100})
    void followingLinkToTheEndReturnsEverySaleOnceInArrivalOrder(int pageLimit) {
        for (UUID customer : customers) {
            List<String> expected = ids(http.allPosRecords(customer, 100));

            List<JsonNode> read = http.allPosRecords(customer, pageLimit);

            assertThat(ids(read)).isEqualTo(expected).doesNotHaveDuplicates().hasSizeGreaterThanOrEqualTo(25);
            // Sale ids follow the source-wide arrival sequence.
            assertThat(ids(read)).isSorted();
        }
    }

    @Test
    void caughtUpIsAnEmptyArrayWithNoLink() {
        UUID customer = customers.getFirst();
        String end = http.readPosToTheEnd(customer, null, 100).lastSaleId();

        HttpResponse<String> response = http.get(TestHttp.posPath(customer, end, 100));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json(response).isArray()).isTrue();
        assertThat(json(response)).isEmpty();
        assertThat(response.headers().firstValue("Link")).isEmpty();
    }

    @Test
    void resumingFromTheEndReturnsExactlyWhatArrivedSinceInOrder() {
        UUID customer = customers.get(2);
        TestHttp.PosRead before = http.readPosToTheEnd(customer, null, 100);

        HttpResponse<String> emitted = http.postJson("/admin/emit", """
                {"source":"POS","customerId":"%s","count":3}""".formatted(customer));
        assertThat(emitted.statusCode()).isEqualTo(200);
        List<String> emittedIds = new ArrayList<>();
        json(emitted).path("transactionIds").forEach(id -> emittedIds.add(id.asString()));

        TestHttp.PosRead after = http.readPosToTheEnd(customer, before.lastSaleId(), 2);

        assertThat(ids(after.records())).hasSize(3).isEqualTo(emittedIds);
        assertThat(after.lastSaleId()).isEqualTo(emittedIds.getLast());
    }

    @Test
    void unknownMerchantGetsAnEmptyArrayWithNoLink() {
        HttpResponse<String> response = http.get(TestHttp.posPath(UUID.randomUUID(), null, 10));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json(response).isArray()).isTrue();
        assertThat(json(response)).isEmpty();
        assertThat(response.headers().firstValue("Link")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "/pos/merchants/" + SENT_VALUE + "/sales",
        // %S upper-cases the merchant: only the lower-case form is the contract's.
        "/pos/merchants/%S/sales",
        "/pos/merchants/%s/sales?pageLimit=0",
        "/pos/merchants/%s/sales?pageLimit=101",
        "/pos/merchants/%s/sales?pageLimit=" + SENT_VALUE,
        "/pos/merchants/%s/sales?pageLimit=",
        "/pos/merchants/%s/sales?pageLimit=99999999999",
        "/pos/merchants/%s/sales?startingAfter=",
        "/pos/merchants/%s/sales?startingAfter=" + SENT_VALUE,
        "/pos/merchants/%s/sales?startingAfter=POS-999999"
    })
    void badRequestIsRefusedWithoutRepeatingTheValue(String path) {
        HttpResponse<String> response = http.get(path.formatted(customers.getFirst()));

        assertRefused(response);
        assertThat(response.body())
                .doesNotContain("POS-999999")
                .doesNotContain("99999999999")
                .doesNotContain("101")
                .doesNotContain(customers.getFirst().toString().toUpperCase(Locale.ROOT));
    }

    @Test
    void aSaleOfAnotherMerchantIsNoStartingPoint() {
        String foreign = http.allPosRecords(customers.get(1), 100).getFirst().path("saleId").asString();

        HttpResponse<String> response = http.get(TestHttp.posPath(customers.getFirst(), foreign, 10));

        assertRefused(response);
        assertThat(response.body()).doesNotContain(foreign);
        // Nor for a merchant the source does not know.
        assertRefused(http.get(TestHttp.posPath(UUID.randomUUID(), foreign, 10)));
    }

    @Test
    void eachCustomerGetsOnlyTheirOwnSalesAndIdsAreUnique() {
        Set<String> seen = new HashSet<>();
        for (UUID customer : customers) {
            List<String> ids = ids(http.allPosRecords(customer, 100));
            assertThat(ids).isNotEmpty();
            for (String id : ids) {
                assertThat(seen.add(id)).as(id + " appears for two customers").isTrue();
            }
        }
    }

    @Test
    void noFieldHoldsAFullCardNumber() {
        for (UUID customer : customers) {
            for (JsonNode sale : http.allPosRecords(customer, 100)) {
                sale.properties().forEach(field -> assertThat(CARD_NUMBER.matcher(field.getValue().asString()).find())
                        .as(field.getKey() + " of " + sale).isFalse());
            }
        }
    }

    @Test
    void eachCustomersSeedCoversEveryKindWithSettlementCreditsAndDebits() {
        for (UUID customer : customers) {
            Set<String> kinds = new HashSet<>();
            List<JsonNode> seeded = http.allPosRecords(customer, 100).subList(0, PosMock.SEED_RECORDS_PER_CUSTOMER);
            seeded.forEach(sale -> kinds.add(sign(sale) + " | " + sale.path("itemSummary").asString()));
            assertThat(kinds).hasSize(PosRecordFactory.KINDS.size());
            assertThat(seeded)
                    .anyMatch(sale -> !isDebit(sale)
                            && sale.path("itemSummary").asString().toLowerCase(Locale.ROOT).contains("settlement"))
                    .anyMatch(PosMockTest::isDebit);
        }
    }

    @Test
    void settlementsAreCreditsAndRefundsAndFeesAreDebits() {
        for (JsonNode sale : http.allPosRecords(customers.getFirst(), 100)) {
            String summary = sale.path("itemSummary").asString().toLowerCase(Locale.ROOT);
            if (summary.contains("settlement")) {
                assertThat(isDebit(sale)).as(sale.toString()).isFalse();
            }
            if (summary.contains("refund") || summary.contains("fee")) {
                assertThat(isDebit(sale)).as(sale.toString()).isTrue();
            }
        }
    }

    @Test
    void amountsAreTwoDecimalStringsAndTimesAreWholeSecondsAtPlusTwo() {
        UUID customer = customers.getFirst();
        String end = http.readPosToTheEnd(customer, null, 100).lastSaleId();
        HttpResponse<String> emit = http.postJson("/admin/emit", """
                {"source":"POS","customerId":"%s","count":1,"transactedAt":"2026-01-02T23:04:05.678Z"}"""
                .formatted(customer));
        assertThat(emit.statusCode()).isEqualTo(200);

        JsonNode emitted = http.readPosToTheEnd(customer, end, 100).records().getFirst();

        assertThat(emitted.path("timestamp").asString()).isEqualTo("2026-01-03T01:04:05+02:00");
        HttpResponse<String> raw = http.get(TestHttp.posPath(customer, null, 100));
        assertThat(raw.body()).doesNotContain("\"signedAmount\":-").doesNotContain("\"signedAmount\":1");
        for (JsonNode sale : json(raw)) {
            assertThat(sale.path("signedAmount").isString()).as(sale.toString()).isTrue();
            String amount = sale.path("signedAmount").asString();
            assertThat(amount).matches(SIGNED_AMOUNT);
            assertThat(new BigDecimal(amount).signum()).isNotZero();
            assertThat(sale.path("timestamp").asString()).matches(TIMESTAMP);
            assertThat(OffsetDateTime.parse(sale.path("timestamp").asString()).getOffset())
                    .isEqualTo(ZoneOffset.ofHours(2));
            assertThat(sale.path("currency").asString()).isEqualTo("ZAR");
            assertThat(sale.path("terminalId").asString()).matches("^T-00\\d{2}$");
            assertThat(sale.path("saleId").asString()).matches("^POS-\\d{6}$");
        }
    }

    @Test
    void shapeAndPaginationDifferFromCardEftAndVoucher() {
        HttpResponse<String> response = http.get(TestHttp.posPath(customers.getFirst(), null, 1));
        JsonNode pos = json(response);

        // A bare array paged by a header, not an envelope paged by a body field.
        assertThat(pos.isArray()).isTrue();
        assertThat(response.headers().firstValue("Link")).isPresent();
        JsonNode sale = pos.get(0);
        assertThat(sale.has("transactionId")).isFalse();
        assertThat(sale.has("paymentId")).isFalse();
        assertThat(sale.has("voucherEventId")).isFalse();
        assertThat(sale.has("amount")).isFalse();
        assertThat(sale.has("value")).isFalse();
        assertThat(sale.has("saleId")).isTrue();
        assertThat(sale.has("signedAmount")).isTrue();
    }

    @Test
    void sameSeedGivesTheSameSales() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-16T08:00:00Z"), ZoneOffset.UTC);
        MockProperties properties = new MockProperties(42, new MockProperties.Generator(false, Duration.ofSeconds(20)));
        DemoCustomers demo = new DemoCustomers();

        PosMock first = new PosMock(demo, properties, clock);
        PosMock second = new PosMock(demo, properties, clock);
        PosMock otherSeed = new PosMock(demo, new MockProperties(43, properties.generator()), clock);

        for (UUID customer : customers) {
            assertThat(first.after(customer, null, 100)).isEqualTo(second.after(customer, null, 100));
            assertThat(first.after(customer, null, 100)).isNotEqualTo(otherSeed.after(customer, null, 100));
            assertThat(first.after(customer, null, 100).orElseThrow().sales()).hasSize(PosMock.SEED_RECORDS_PER_CUSTOMER);
        }
        Instant late = Instant.parse("2026-01-01T00:00:00Z");
        assertThat(first.emit(customers.getFirst(), 3, late)).isEqualTo(second.emit(customers.getFirst(), 3, late));
        assertThat(new PosRecordFactory(7).create(12, late)).isEqualTo(new PosRecordFactory(7).create(12, late));
    }

    private static void assertRefused(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(400);
        JsonNode body = json(response);
        assertThat(body.path("error").asString()).isEqualTo("invalid_request");
        assertThat(body.path("message").asString()).isNotBlank();
        assertThat(response.body()).doesNotContain(SENT_VALUE);
    }

    private static boolean isDebit(JsonNode sale) {
        return sale.path("signedAmount").asString().startsWith("-");
    }

    private static String sign(JsonNode sale) {
        return isDebit(sale) ? "-" : "+";
    }

    private static List<String> ids(Iterable<JsonNode> sales) {
        List<String> ids = new ArrayList<>();
        sales.forEach(sale -> ids.add(sale.path("saleId").asString()));
        return ids;
    }
}
