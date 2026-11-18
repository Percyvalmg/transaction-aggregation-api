package com.percyvalmasuku.txagg.mocks.cashvoucher;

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
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/** The cash-voucher endpoint over HTTP: seq pagination, isolation between customers, refusals and the data. */
@RunningMock
class CashVoucherMockTest {

    /** A full card number: 13 to 19 digits, possibly grouped by spaces or dashes. */
    private static final Pattern CARD_NUMBER = Pattern.compile("\\d(?:[ -]?\\d){12,18}");

    /** Reads JSON numbers as exact decimals, trailing zeros kept. */
    private static final JsonMapper EXACT = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .configure(JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS, true)
            .configure(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES, false)
            .build();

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
    void firstPageHoldsTheTwentyFiveSeededEventsInSeqOrder() {
        UUID customer = customers.getFirst();

        JsonNode body = json(http.get(TestHttp.voucherPath(customer, 0, 100)));

        List<JsonNode> events = new ArrayList<>();
        body.path("events").forEach(events::add);
        assertThat(events).hasSizeGreaterThanOrEqualTo(CashVoucherMock.SEED_RECORDS_PER_CUSTOMER);
        List<Long> seqs = events.stream().map(event -> event.path("seq").asLong()).toList();
        assertThat(seqs).isSorted().doesNotHaveDuplicates();
        assertThat(body.path("lastSeq").asLong()).isEqualTo(seqs.getLast());
        // Seeding interleaves customers, so one customer's seqs skip the others'.
        assertThat(seqs.get(1) - seqs.get(0)).isEqualTo(customers.size());
    }

    @Test
    void defaultMaxIsOneHundred() {
        UUID customer = customers.getFirst();
        HttpResponse<String> emitted = http.postJson("/admin/emit", """
                {"source":"CASH_VOUCHER","customerId":"%s","count":120}""".formatted(customer));
        assertThat(emitted.statusCode()).isEqualTo(200);

        JsonNode body = json(http.get("/cash-vouchers/events?accountRef=" + customer + "&sinceSeq=0"));

        assertThat(body.path("events")).hasSize(CashVoucherController.DEFAULT_MAX);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 7, 25, 500})
    void followingLastSeqToTheEndReturnsEveryEventOnceInArrivalOrder(int max) {
        for (UUID customer : customers) {
            List<String> expected = ids(http.allVoucherRecords(customer, 500));

            List<JsonNode> read = http.allVoucherRecords(customer, max);

            assertThat(ids(read)).isEqualTo(expected).doesNotHaveDuplicates().hasSizeGreaterThanOrEqualTo(25);
            assertThat(read.stream().map(event -> event.path("seq").asLong()).toList()).isSorted();
        }
    }

    @Test
    void caughtUpIsAnEmptyListEchoingSinceSeq() {
        UUID customer = customers.getFirst();
        long end = http.readVouchersToTheEnd(customer, 0, 500).lastSeq();

        HttpResponse<String> response = http.get(TestHttp.voucherPath(customer, end, 100));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json(response).path("events").isArray()).isTrue();
        assertThat(json(response).path("events")).isEmpty();
        assertThat(json(response).path("lastSeq").asLong()).isEqualTo(end);
    }

    @Test
    void sinceSeqBeyondTheEndIsNotAnError() {
        HttpResponse<String> response = http.get(TestHttp.voucherPath(customers.getFirst(), Long.MAX_VALUE, 10));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json(response).path("events")).isEmpty();
        assertThat(json(response).path("lastSeq").asLong()).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    void resumingFromTheEndReturnsExactlyWhatArrivedSinceInOrder() {
        UUID customer = customers.get(2);
        TestHttp.VoucherRead before = http.readVouchersToTheEnd(customer, 0, 500);

        HttpResponse<String> emitted = http.postJson("/admin/emit", """
                {"source":"CASH_VOUCHER","customerId":"%s","count":3}""".formatted(customer));
        assertThat(emitted.statusCode()).isEqualTo(200);
        List<String> emittedIds = new ArrayList<>();
        json(emitted).path("transactionIds").forEach(id -> emittedIds.add(id.asString()));

        TestHttp.VoucherRead after = http.readVouchersToTheEnd(customer, before.lastSeq(), 2);

        assertThat(ids(after.records())).hasSize(3).isEqualTo(emittedIds);
        assertThat(after.lastSeq()).isEqualTo(after.records().getLast().path("seq").asLong());
    }

    @Test
    void unknownAccountGetsAnEmptyListAndItsSinceSeqBack() {
        JsonNode body = json(http.get(TestHttp.voucherPath(UUID.randomUUID(), 7, 10)));

        assertThat(body.path("events")).isEmpty();
        assertThat(body.path("lastSeq").asLong()).isEqualTo(7);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "/cash-vouchers/events?sinceSeq=0",
        "/cash-vouchers/events?accountRef=" + SENT_VALUE + "&sinceSeq=0",
        // %S upper-cases the account: only the lower-case form is the contract's.
        "/cash-vouchers/events?accountRef=%S&sinceSeq=0",
        "/cash-vouchers/events?accountRef=%s",
        "/cash-vouchers/events?accountRef=%s&sinceSeq=-1",
        "/cash-vouchers/events?accountRef=%s&sinceSeq=" + SENT_VALUE,
        "/cash-vouchers/events?accountRef=%s&sinceSeq=",
        "/cash-vouchers/events?accountRef=%s&sinceSeq=99999999999999999999",
        "/cash-vouchers/events?accountRef=%s&sinceSeq=0&max=0",
        "/cash-vouchers/events?accountRef=%s&sinceSeq=0&max=501",
        "/cash-vouchers/events?accountRef=%s&sinceSeq=0&max=" + SENT_VALUE,
        "/cash-vouchers/events?accountRef=%s&sinceSeq=0&max=99999999999"
    })
    void badRequestIsRefusedWithoutRepeatingTheValue(String path) {
        HttpResponse<String> response = http.get(path.formatted(customers.getFirst()));

        assertThat(response.statusCode()).isEqualTo(400);
        JsonNode body = json(response);
        assertThat(body.path("status").asInt()).isEqualTo(400);
        assertThat(body.path("detail").asString()).isNotBlank();
        assertThat(response.body())
                .doesNotContain(SENT_VALUE)
                .doesNotContain("99999999999")
                .doesNotContain("-1")
                .doesNotContain(customers.getFirst().toString().toUpperCase(Locale.ROOT));
    }

    @Test
    void eachCustomerGetsOnlyTheirOwnEventsAndIdsAreUnique() {
        Set<String> seen = new HashSet<>();
        for (UUID customer : customers) {
            List<String> ids = ids(http.allVoucherRecords(customer, 500));
            assertThat(ids).isNotEmpty();
            for (String id : ids) {
                assertThat(seen.add(id)).as(id + " appears for two customers").isTrue();
            }
        }
    }

    /** Text fields only: {@code occurredAtEpochMs} is a 13-digit timestamp by the description. */
    @Test
    void noTextFieldHoldsAFullCardNumber() {
        for (UUID customer : customers) {
            for (JsonNode event : http.allVoucherRecords(customer, 500)) {
                event.properties().stream().filter(field -> field.getValue().isString())
                        .forEach(field -> assertThat(CARD_NUMBER.matcher(field.getValue().asString()).find())
                                .as(field.getKey() + " of " + event).isFalse());
            }
        }
    }

    @Test
    void eachCustomersSeedCoversEveryKindAndBothEventTypes() {
        for (UUID customer : customers) {
            Set<String> kinds = new HashSet<>();
            Set<String> types = new HashSet<>();
            http.allVoucherRecords(customer, 500).subList(0, CashVoucherMock.SEED_RECORDS_PER_CUSTOMER).forEach(event -> {
                kinds.add(event.path("eventType").asString() + " | " + event.path("outlet").asString());
                types.add(event.path("eventType").asString());
            });
            assertThat(kinds).hasSize(CashVoucherRecordFactory.KINDS.size());
            assertThat(types).containsExactlyInAnyOrder("ISSUED", "REDEEMED");
        }
    }

    @Test
    void outletsAreSyntheticRetailAndSpazaNames() {
        Set<String> outlets = new HashSet<>();
        http.allVoucherRecords(customers.getFirst(), 500).forEach(event -> outlets.add(event.path("outlet").asString()));

        assertThat(outlets)
                .anyMatch(outlet -> outlet.startsWith("Demo Cash Outlet"))
                .anyMatch(outlet -> outlet.contains("Spaza"))
                .anyMatch(outlet -> outlet.contains("Retail"));
    }

    @Test
    void valuesAreTwoDecimalNumbersAndTimesAreEpochMillis() {
        UUID customer = customers.getFirst();
        long end = http.readVouchersToTheEnd(customer, 0, 500).lastSeq();
        HttpResponse<String> emit = http.postJson("/admin/emit", """
                {"source":"CASH_VOUCHER","customerId":"%s","count":1,"transactedAt":"2026-01-02T23:04:05.678Z"}"""
                .formatted(customer));
        assertThat(emit.statusCode()).isEqualTo(200);

        JsonNode emitted = http.readVouchersToTheEnd(customer, end, 100).records().getFirst();

        assertThat(emitted.path("occurredAtEpochMs").asLong())
                .isEqualTo(Instant.parse("2026-01-02T23:04:05.678Z").toEpochMilli());
        HttpResponse<String> raw = http.get(TestHttp.voucherPath(customer, 0, 500));
        assertThat(raw.body()).matches("(?s).*\"value\":\\d+\\.\\d{2}[,}].*").doesNotContain("\"value\":\"");
        for (JsonNode event : EXACT.readTree(raw.body()).path("events")) {
            assertThat(event.path("value").isNumber()).isTrue();
            BigDecimal value = event.path("value").decimalValue();
            assertThat(value.scale()).as(event.toString()).isEqualTo(2);
            assertThat(value).isPositive();
            assertThat(event.path("occurredAtEpochMs").isIntegralNumber()).isTrue();
            assertThat(event.path("currencyCode").asString()).isEqualTo("ZAR");
            assertThat(event.path("eventType").asString()).isIn("ISSUED", "REDEEMED");
            assertThat(event.path("voucherEventId").asString())
                    .isEqualTo("CV-%08d".formatted(event.path("seq").asLong()));
        }
    }

    @Test
    void shapeAndPaginationDifferFromCardAndEft() {
        JsonNode voucher = json(http.get(TestHttp.voucherPath(customers.getFirst(), 0, 1)));

        assertThat(voucher.has("content")).isFalse();
        assertThat(voucher.has("page")).isFalse();
        assertThat(voucher.has("items")).isFalse();
        assertThat(voucher.has("next")).isFalse();
        assertThat(voucher.has("lastSeq")).isTrue();
        JsonNode event = voucher.path("events").get(0);
        assertThat(event.has("transactionId")).isFalse();
        assertThat(event.has("paymentId")).isFalse();
        assertThat(event.has("amount")).isFalse();
        assertThat(event.has("voucherEventId")).isTrue();
    }

    @Test
    void sameSeedGivesTheSameEvents() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-16T08:00:00Z"), ZoneOffset.UTC);
        MockProperties properties = new MockProperties(42, new MockProperties.Generator(false, Duration.ofSeconds(20)));
        DemoCustomers demo = new DemoCustomers();

        CashVoucherMock first = new CashVoucherMock(demo, properties, clock);
        CashVoucherMock second = new CashVoucherMock(demo, properties, clock);
        CashVoucherMock otherSeed = new CashVoucherMock(demo, new MockProperties(43, properties.generator()), clock);

        for (UUID customer : customers) {
            assertThat(first.after(customer, 0, 100)).isEqualTo(second.after(customer, 0, 100));
            assertThat(first.after(customer, 0, 100)).isNotEqualTo(otherSeed.after(customer, 0, 100));
            assertThat(first.after(customer, 0, 100).events()).hasSize(CashVoucherMock.SEED_RECORDS_PER_CUSTOMER);
        }
        Instant late = Instant.parse("2026-01-01T00:00:00Z");
        assertThat(first.emit(customers.getFirst(), 3, late)).isEqualTo(second.emit(customers.getFirst(), 3, late));
        assertThat(new CashVoucherRecordFactory(7).create(12, late))
                .isEqualTo(new CashVoucherRecordFactory(7).create(12, late));
    }

    private static List<String> ids(Iterable<JsonNode> events) {
        List<String> ids = new ArrayList<>();
        events.forEach(event -> ids.add(event.path("voucherEventId").asString()));
        return ids;
    }
}
