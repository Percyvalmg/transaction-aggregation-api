package com.percyvalmasuku.txagg.mocks.card;

import static com.percyvalmasuku.txagg.mocks.TestHttp.json;
import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.mocks.RunningMock;
import com.percyvalmasuku.txagg.mocks.TestHttp;
import com.percyvalmasuku.txagg.mocks.config.MockProperties;
import com.percyvalmasuku.txagg.mocks.fixture.DemoCustomers;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import tools.jackson.databind.JsonNode;

/** The card endpoint over HTTP: paging, isolation between customers, refusals and the data itself. */
@RunningMock
class CardMockTest {

    /** Illustrative MCC signals of the category taxonomy. */
    private static final Map<String, String> TAXONOMY_SIGNALS = Map.ofEntries(
            Map.entry("4814", "Telecoms & internet"),
            Map.entry("5541", "Fuel & transport"),
            Map.entry("5542", "Fuel & transport"),
            Map.entry("5300", "Stock & supplies"),
            Map.entry("5251", "Vehicle & equipment"),
            Map.entry("7538", "Vehicle & equipment"),
            Map.entry("4511", "Travel & entertainment"),
            Map.entry("7011", "Travel & entertainment"),
            Map.entry("5812", "Travel & entertainment"));

    /** A full card number: 12 to 19 digits, possibly grouped by spaces or dashes. */
    private static final Pattern CARD_NUMBER = Pattern.compile("\\d(?:[ -]?\\d){11,18}");

    private static final String SENT_VALUE = "sentinel-77231";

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
    void firstPageHoldsTheFirstRecordsInArrivalOrder() {
        UUID customer = customers.getFirst();
        List<JsonNode> all = http.allCardRecords(customer, 200);

        JsonNode body = json(http.get("/card/transactions?customerId=" + customer + "&page=0&size=4"));

        assertThat(body.path("page").asInt()).isZero();
        assertThat(body.path("size").asInt()).isEqualTo(4);
        assertThat(body.path("totalElements").asLong()).isEqualTo(all.size());
        assertThat(body.path("totalPages").asInt()).isEqualTo((all.size() + 3) / 4);
        assertThat(ids(body.path("content"))).isEqualTo(ids(all.subList(0, 4)));
    }

    @Test
    void defaultsArePageZeroOfFifty() {
        JsonNode body = json(http.get("/card/transactions?customerId=" + customers.getFirst()));

        assertThat(body.path("page").asInt()).isZero();
        assertThat(body.path("size").asInt()).isEqualTo(50);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 7, 50, 200})
    void pagingToTheEndReturnsEveryRecordOnceInArrivalOrder(int size) {
        for (UUID customer : customers) {
            long total = http.cardTotal(customer);

            List<String> ids = ids(http.allCardRecords(customer, size));

            assertThat(ids).hasSize((int) total).doesNotHaveDuplicates();
            assertThat(ids).isSortedAccordingTo((a, b) -> Long.compare(sequence(a), sequence(b)));
        }
    }

    @Test
    void pastTheEndIsAnEmptyValidPage() {
        UUID customer = customers.getFirst();
        HttpResponse<String> response = http.get("/card/transactions?customerId=" + customer + "&page=999&size=50");

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = json(response);
        assertThat(body.path("content").isArray()).isTrue();
        assertThat(body.path("content")).isEmpty();
        assertThat(body.path("page").asInt()).isEqualTo(999);
        assertThat(body.path("totalElements").asLong()).isEqualTo(http.cardTotal(customer));
    }

    @Test
    void unknownCustomerGetsAnEmptyPageWithZeroTotals() {
        HttpResponse<String> response = http.get("/card/transactions?customerId=" + UUID.randomUUID());

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = json(response);
        assertThat(body.path("content")).isEmpty();
        assertThat(body.path("totalElements").asLong()).isZero();
        assertThat(body.path("totalPages").asInt()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "?customerId=" + SENT_VALUE,
        "?customerId=%s&page=-1",
        "?customerId=%s&page=" + SENT_VALUE,
        "?customerId=%s&size=0",
        "?customerId=%s&size=201",
        "?customerId=%s&size=" + SENT_VALUE,
        "?customerId=%s&page=99999999999",
        // %S upper-cases the customer id: only the lower-case form is the contract's.
        "?customerId=%S"
    })
    void badRequestIsRefusedWithoutRepeatingTheValue(String query) {
        HttpResponse<String> response = http.get("/card/transactions" + query.formatted(customers.getFirst()));

        assertThat(response.statusCode()).isEqualTo(400);
        JsonNode body = json(response);
        assertThat(body.path("code").asString()).isEqualTo("INVALID_PARAMETER");
        assertThat(body.path("message").asString()).isNotBlank();
        assertThat(response.body()).doesNotContain(SENT_VALUE).doesNotContain("99999999999");
    }

    @Test
    void eachCustomerGetsOnlyTheirOwnRecordsAndIdsAreUnique() {
        Set<String> seen = new HashSet<>();
        for (UUID customer : customers) {
            List<String> ids = ids(http.allCardRecords(customer, 200));
            assertThat(ids).isNotEmpty();
            for (String id : ids) {
                assertThat(seen.add(id)).as(id + " appears for two customers").isTrue();
            }
        }
    }

    @Test
    void noFieldHoldsAFullCardNumber() {
        for (UUID customer : customers) {
            for (JsonNode cardRecord : http.allCardRecords(customer, 200)) {
                cardRecord.properties().forEach(field -> assertThat(CARD_NUMBER.matcher(field.getValue().asString()).find())
                        .as(field.getKey() + " of " + cardRecord).isFalse());
                assertThat(cardRecord.path("maskedCard").asString()).matches("XXXX-XXXX-XXXX-\\d{4}");
            }
        }
    }

    @Test
    void merchantCodesSpanSeveralTaxonomyCategoriesAndKeepLeadingZeros() {
        List<String> mccs = new ArrayList<>();
        customers.forEach(customer ->
                http.allCardRecords(customer, 200).forEach(cardRecord -> mccs.add(cardRecord.path("mcc").asString())));

        assertThat(mccs).allMatch(mcc -> mcc.matches("\\d{4}"));
        Set<String> categories = mccs.stream()
                .filter(TAXONOMY_SIGNALS::containsKey)
                .map(TAXONOMY_SIGNALS::get)
                .collect(Collectors.toSet());
        assertThat(categories).hasSizeGreaterThanOrEqualTo(4);
        assertThat(mccs)
                .anyMatch(mcc -> mcc.startsWith("0"))
                .anyMatch(mcc -> !TAXONOMY_SIGNALS.containsKey(mcc) && !mcc.startsWith("0"));
    }

    @Test
    void transactionTimesAreUtcAndMoneyIsIntegerMinorUnits() {
        for (JsonNode cardRecord : http.allCardRecords(customers.getFirst(), 200)) {
            assertThat(cardRecord.path("transactedAt").asString()).endsWith("Z");
            Instant.parse(cardRecord.path("transactedAt").asString());
            assertThat(cardRecord.path("amountMinor").isIntegralNumber()).isTrue();
            assertThat(cardRecord.path("amountMinor").asLong()).isPositive();
            assertThat(cardRecord.path("currency").asString()).isEqualTo("ZAR");
            assertThat(cardRecord.path("type").asString()).isIn("PURCHASE", "REFUND");
        }
    }

    @Test
    void sameSeedGivesTheSameRecords() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-16T08:00:00Z"), ZoneOffset.UTC);
        MockProperties properties = new MockProperties(42, new MockProperties.Generator(false, Duration.ofSeconds(20)));
        DemoCustomers demo = new DemoCustomers();

        CardMock first = new CardMock(demo, properties, clock);
        CardMock second = new CardMock(demo, properties, clock);
        CardMock otherSeed = new CardMock(
                demo, new MockProperties(43, properties.generator()), clock);

        for (UUID customer : customers) {
            assertThat(first.page(customer, 0, 200)).isEqualTo(second.page(customer, 0, 200));
            assertThat(first.page(customer, 0, 200)).isNotEqualTo(otherSeed.page(customer, 0, 200));
        }
        Instant late = Instant.parse("2026-01-01T00:00:00Z");
        assertThat(first.emit(customers.getFirst(), 3, late)).isEqualTo(second.emit(customers.getFirst(), 3, late));
        assertThat(new CardRecordFactory(7).create(12, late)).isEqualTo(new CardRecordFactory(7).create(12, late));
    }

    private static List<String> ids(Iterable<JsonNode> records) {
        List<String> ids = new ArrayList<>();
        records.forEach(cardRecord -> ids.add(cardRecord.path("transactionId").asString()));
        return ids;
    }

    private static long sequence(String transactionId) {
        return Long.parseLong(transactionId.substring("CRD-".length()));
    }
}
