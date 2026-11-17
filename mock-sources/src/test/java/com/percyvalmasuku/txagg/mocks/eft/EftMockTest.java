package com.percyvalmasuku.txagg.mocks.eft;

import static com.percyvalmasuku.txagg.mocks.TestHttp.json;
import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.mocks.RunningMock;
import com.percyvalmasuku.txagg.mocks.TestHttp;
import com.percyvalmasuku.txagg.mocks.config.MockProperties;
import com.percyvalmasuku.txagg.mocks.fixture.DemoCustomers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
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

/** The EFT endpoint over HTTP: token pagination, isolation between customers, refusals and the data. */
@RunningMock
class EftMockTest {

    /** A full card number: 13 to 19 digits, possibly grouped by spaces or dashes. */
    private static final Pattern CARD_NUMBER = Pattern.compile("\\d(?:[ -]?\\d){12,18}");

    /** Keywords the taxonomy's signals cover; each must appear in some reference or counterparty. */
    private static final List<String> KEYWORDS = List.of(
            "salary", "wages", "rent", "lease", "sars", "vat", "paye", "uif", "own account transfer",
            "electricity", "municipal", "insurance", "loan repayment", "payment received", "interest received");

    private static final String SENT_VALUE = "c2VudGluZWw3NzIzMQ";

    @Value("${local.server.port}")
    private int port;

    private TestHttp http;
    private List<UUID> customers;

    @BeforeEach
    void setUp() {
        http = new TestHttp(port);
        customers = DemoCustomers.load();
    }

    private static String encode(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.US_ASCII));
    }

    @Test
    void firstBatchHoldsTheFirstTwentyFiveRecordsInArrivalOrder() {
        UUID customer = customers.getFirst();
        List<JsonNode> all = http.allEftRecords(customer, 100);

        JsonNode body = json(http.get("/eft/customers/" + customer + "/payments"));

        assertThat(ids(body.path("items"))).isEqualTo(ids(all.subList(0, 25)));
        assertThat(body.path("next").asString()).isEqualTo(encode("eft:25"));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 7, 25, 100})
    void followingTokensToTheEndReturnsEveryRecordOnceInArrivalOrder(int limit) {
        for (UUID customer : customers) {
            List<String> expected = ids(http.allEftRecords(customer, 100));

            List<String> ids = ids(http.allEftRecords(customer, limit));

            assertThat(ids).isEqualTo(expected).doesNotHaveDuplicates().hasSizeGreaterThanOrEqualTo(25);
            assertThat(ids).isSortedAccordingTo((a, b) -> Long.compare(sequence(a), sequence(b)));
        }
    }

    @Test
    void caughtUpIsAnEmptyBatchWithTheSameToken() {
        UUID customer = customers.getFirst();
        String end = http.readEftToTheEnd(customer, null, 100).next();

        HttpResponse<String> response = http.get(TestHttp.eftPath(customer, end, 100));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json(response).path("items").isArray()).isTrue();
        assertThat(json(response).path("items")).isEmpty();
        assertThat(json(response).path("next").asString()).isEqualTo(end);
    }

    @Test
    void resumingFromTheEndReturnsExactlyWhatArrivedSinceInOrder() {
        UUID customer = customers.get(2);
        TestHttp.EftRead before = http.readEftToTheEnd(customer, null, 100);

        HttpResponse<String> emitted = http.postJson("/admin/emit", """
                {"source":"EFT","customerId":"%s","count":3}""".formatted(customer));
        assertThat(emitted.statusCode()).isEqualTo(200);
        List<String> emittedIds = new ArrayList<>();
        json(emitted).path("transactionIds").forEach(id -> emittedIds.add(id.asString()));

        TestHttp.EftRead after = http.readEftToTheEnd(customer, before.next(), 2);

        assertThat(ids(after.records())).hasSize(3).isEqualTo(emittedIds);
        assertThat(after.next()).isEqualTo(encode("eft:" + (before.records().size() + 3)));
    }

    @Test
    void unknownCustomerGetsAnEmptyBatchAndAUsableToken() {
        UUID stranger = UUID.randomUUID();

        JsonNode body = json(http.get("/eft/customers/" + stranger + "/payments"));

        assertThat(body.path("items")).isEmpty();
        assertThat(body.path("next").asString()).isEqualTo(encode("eft:0"));
        assertThat(http.get(TestHttp.eftPath(stranger, body.path("next").asString(), 10)).statusCode())
                .isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        // Garbage, a foreign token, a token past the end, a padded and a too-long token.
        "/eft/customers/%s/payments?after=" + SENT_VALUE,
        "/eft/customers/%s/payments?after=Y2FyZDo1",
        "/eft/customers/%s/payments?after=ZWZ0OjEwMDAwMDA",
        "/eft/customers/%s/payments?after=ZWZ0OjA=",
        "/eft/customers/%s/payments?after=ZWZ0OjAx",
        "/eft/customers/%s/payments?after=",
        "/eft/customers/%s/payments?limit=0",
        "/eft/customers/%s/payments?limit=101",
        "/eft/customers/%s/payments?limit=" + SENT_VALUE,
        "/eft/customers/%s/payments?limit=99999999999",
        "/eft/customers/" + SENT_VALUE + "/payments",
        // %S upper-cases the customer id: only the lower-case form is the contract's.
        "/eft/customers/%S/payments"
    })
    void badRequestIsRefusedWithoutRepeatingTheValue(String path) {
        HttpResponse<String> response = http.get(path.formatted(customers.getFirst()));

        assertThat(response.statusCode()).isEqualTo(400);
        JsonNode body = json(response);
        assertThat(body.path("errorCode").asString()).isEqualTo("EFT-400");
        assertThat(body.path("errorDescription").asString()).isNotBlank();
        assertThat(response.body())
                .doesNotContain(SENT_VALUE)
                .doesNotContain("99999999999")
                .doesNotContain("ZWZ0")
                .doesNotContain("Y2Fy")
                .doesNotContain(customers.getFirst().toString().toUpperCase(Locale.ROOT));
    }

    @Test
    void aLongTokenIsRefused() {
        String longToken = encode("eft:" + "0".repeat(300));

        assertThat(http.get(TestHttp.eftPath(customers.getFirst(), longToken, 10)).statusCode()).isEqualTo(400);
    }

    @Test
    void aTokenPastAnotherCustomersEndIsRefused() {
        UUID busy = customers.get(1);
        HttpResponse<String> emitted = http.postJson("/admin/emit", """
                {"source":"EFT","customerId":"%s","count":5}""".formatted(busy));
        assertThat(emitted.statusCode()).isEqualTo(200);
        String busyEnd = http.readEftToTheEnd(busy, null, 100).next();

        HttpResponse<String> response = http.get(TestHttp.eftPath(UUID.randomUUID(), busyEnd, 10));

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).doesNotContain(busyEnd);
    }

    @Test
    void eachCustomerGetsOnlyTheirOwnRecordsAndIdsAreUnique() {
        Set<String> seen = new HashSet<>();
        for (UUID customer : customers) {
            List<String> ids = ids(http.allEftRecords(customer, 100));
            assertThat(ids).isNotEmpty();
            for (String id : ids) {
                assertThat(seen.add(id)).as(id + " appears for two customers").isTrue();
            }
        }
    }

    @Test
    void noFieldHoldsAFullCardNumber() {
        for (UUID customer : customers) {
            for (JsonNode eftRecord : http.allEftRecords(customer, 100)) {
                eftRecord.properties().forEach(field -> assertThat(CARD_NUMBER.matcher(field.getValue().asString()).find())
                        .as(field.getKey() + " of " + eftRecord).isFalse());
            }
        }
    }

    @Test
    void referencesCarryPayrollRentTaxAndOwnAccountTransferKeywords() {
        Set<String> texts = new HashSet<>();
        Set<String> ownAccountDirections = new HashSet<>();
        for (UUID customer : customers) {
            for (JsonNode eftRecord : http.allEftRecords(customer, 100)) {
                String text = (eftRecord.path("reference").asString() + " | "
                        + eftRecord.path("counterpartyName").asString()).toLowerCase(Locale.ROOT);
                texts.add(text);
                if (text.contains("own account transfer")) {
                    ownAccountDirections.add(eftRecord.path("debitCreditIndicator").asString());
                }
            }
        }

        for (String keyword : KEYWORDS) {
            assertThat(texts).as(keyword).anyMatch(text -> text.contains(keyword));
        }
        assertThat(ownAccountDirections).containsExactlyInAnyOrder("DR", "CR");
    }

    @Test
    void eachCustomersSeedCoversEveryPaymentKind() {
        for (UUID customer : customers) {
            Set<String> references = new HashSet<>();
            http.allEftRecords(customer, 100).subList(0, EftMock.SEED_RECORDS_PER_CUSTOMER)
                    .forEach(eftRecord -> references.add(eftRecord.path("reference").asString()));
            assertThat(references).hasSize(EftRecordFactory.PAYMENTS.size());
        }
    }

    @Test
    void valueTimesAreLocalSouthAfricanAndMoneyIsTwoDecimalText() {
        UUID customer = customers.getFirst();
        String end = http.readEftToTheEnd(customer, null, 100).next();
        http.postJson("/admin/emit", """
                {"source":"EFT","customerId":"%s","count":1,"transactedAt":"2026-01-02T23:04:05.678Z"}"""
                .formatted(customer));

        JsonNode emitted = http.readEftToTheEnd(customer, end, 100).records().getFirst();

        assertThat(emitted.path("valueDateTime").asString()).isEqualTo("2026-01-03T01:04:05");
        for (JsonNode eftRecord : http.allEftRecords(customer, 100)) {
            assertThat(eftRecord.path("valueDateTime").asString()).matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}");
            assertThat(eftRecord.path("amount").isString()).isTrue();
            assertThat(eftRecord.path("amount").asString()).matches("\\d+\\.\\d{2}");
            assertThat(eftRecord.path("currency").asString()).isEqualTo("ZAR");
            assertThat(eftRecord.path("debitCreditIndicator").asString()).isIn("DR", "CR");
            assertThat(eftRecord.path("paymentId").asString()).matches("EFT-\\d{8}");
        }
    }

    @Test
    void shapeAndPaginationDifferFromCard() {
        UUID customer = customers.getFirst();
        JsonNode eft = json(http.get("/eft/customers/" + customer + "/payments?limit=1"));

        assertThat(eft.has("content")).isFalse();
        assertThat(eft.has("page")).isFalse();
        assertThat(eft.has("next")).isTrue();
        JsonNode eftRecord = eft.path("items").get(0);
        assertThat(eftRecord.has("transactionId")).isFalse();
        assertThat(eftRecord.has("amountMinor")).isFalse();
        assertThat(eftRecord.has("paymentId")).isTrue();
    }

    @Test
    void sameSeedGivesTheSameRecords() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-16T08:00:00Z"), ZoneOffset.UTC);
        MockProperties properties = new MockProperties(42, new MockProperties.Generator(false, Duration.ofSeconds(20)));
        DemoCustomers demo = new DemoCustomers();

        EftMock first = new EftMock(demo, properties, clock);
        EftMock second = new EftMock(demo, properties, clock);
        EftMock otherSeed = new EftMock(demo, new MockProperties(43, properties.generator()), clock);

        for (UUID customer : customers) {
            assertThat(first.after(customer, 0, 100)).isEqualTo(second.after(customer, 0, 100));
            assertThat(first.after(customer, 0, 100)).isNotEqualTo(otherSeed.after(customer, 0, 100));
            assertThat(first.after(customer, 0, 100).items()).hasSize(EftMock.SEED_RECORDS_PER_CUSTOMER);
        }
        Instant late = Instant.parse("2026-01-01T00:00:00Z");
        assertThat(first.emit(customers.getFirst(), 3, late)).isEqualTo(second.emit(customers.getFirst(), 3, late));
        assertThat(new EftRecordFactory(7).create(12, late)).isEqualTo(new EftRecordFactory(7).create(12, late));
    }

    private static List<String> ids(Iterable<JsonNode> records) {
        List<String> ids = new ArrayList<>();
        records.forEach(eftRecord -> ids.add(eftRecord.path("paymentId").asString()));
        return ids;
    }

    private static long sequence(String paymentId) {
        return Long.parseLong(paymentId.substring("EFT-".length()));
    }
}
