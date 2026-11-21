package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

/**
 * The README walkthrough, step by step and in its order, as a reviewer runs it through the host
 * ports: a token from Keycloak, the transactions of all four sources, the taxonomy, each aggregate,
 * an override that moves the aggregates, a sync followed to its end, one source failed while the
 * others keep flowing, and the categoriser stopped while new transactions appear awaiting
 * categorisation. The suite makes no ingestion request: records reach the API through the mock,
 * the scheduled ingestion, the outbox, Kafka and the read model on their own.
 *
 * <p>Needs the stack started with {@code compose.e2e.yaml}: with the mock's generator off, each
 * customer's totals change only through the suite's own emits, which step 2 reads live from the
 * mock, and the override's effect on the aggregates is exact. Where the README waits for the
 * generator, this class emits the records itself. POS is failed and the categoriser stopped for
 * every customer, so no other e2e class may run alongside this one; both are restored when their
 * step ends.
 */
@Isolated
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class WalkthroughIT {

    private static final String USER = "demo-spaza";
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Africa/Johannesburg");
    /** The poll interval is 30 s; two rounds and the relay fit well inside this. */
    private static final Duration ARRIVAL_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration DEADLINE = Duration.ofMinutes(3);
    private static final String FAILED = "POS";
    private static final int EARLY_JANUARY = 7;
    private static final int MAX_RANGE_DAYS = 366;
    private static final int EMITTED = 2;
    private static final List<String> HEALTHY = List.of("CARD", "EFT", "CASH_VOUCHER");
    private static final String CATEGORISER = "categoriser-service";
    private static final String CATEGORISED = "CATEGORISED";
    private static final String PENDING = "PENDING";
    private static final Pattern NEXT_LINK = Pattern.compile("^<([^>]+)>; rel=\"next\"$");

    private String token;
    private String customerId;

    @BeforeEach
    void signIn() {
        token = Keycloak.userToken(USER);
        customerId = Keycloak.claims(token).path("customer_id").asString();
    }

    @Test
    @Order(1)
    void step1TokenFromTheLocalKeycloakNamesTheHostIssuerAndTheCustomer() {
        assertThat(Keycloak.claims(token).path("iss").asString())
                .as("issuer of the host-issued token")
                .isEqualTo(Keycloak.issuer());
        assertThat(customerId).as("customer_id claim of %s", USER).isNotBlank();
    }

    @ParameterizedTest(name = "{0}: every card, EFT, cash-voucher and POS record reaches the API with no request")
    @ValueSource(strings = {"demo-spaza", "demo-salon", "demo-courier"})
    @Order(2)
    void step2TransactionsOfAllFourSourcesAreListedAndGainACategory(String username) {
        String userToken = Keycloak.userToken(username);
        String userCustomerId = Keycloak.claims(userToken).path("customer_id").asString();
        assertThat(userCustomerId).as("customer_id claim of %s", username).isNotBlank();
        long card = mockCardTotal(userCustomerId);
        long eft = mockEftTotal(userCustomerId);
        long voucher = mockVoucherTotal(userCustomerId);
        long pos = mockPosTotal(userCustomerId);
        assertThat(List.of(card, eft, voucher, pos)).as("card, EFT, cash-voucher and POS records the mock holds for %s",
                username).allSatisfy(total -> assertThat(total).isPositive());
        long expected = card + eft + voucher + pos;

        List<JsonNode> items = List.of();
        Instant deadline = Instant.now().plus(ARRIVAL_TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            items = QueryApi.allTransactions(userToken);
            if (items.size() >= expected) {
                break;
            }
            Await.pause();
        }

        if (items.size() != expected) {
            fail("customer %s (%s): the API lists %d transactions, the mock holds %d card, EFT, cash-voucher"
                            + " and POS records, after %s."
                            + " The stack must start on empty volumes with the generator off:"
                            + " docker compose down -v, then"
                            + " docker compose -f compose.yaml -f compose.e2e.yaml up --detach --wait",
                    username, userCustomerId, items.size(), expected, ARRIVAL_TIMEOUT);
        }
        assertCategorisationIsConsistent(items);
        assertThat(items).extracting(item -> item.path("id").asString()).doesNotHaveDuplicates();
        assertThat(List.of(count(items, "EFT"), count(items, "CASH_VOUCHER"), count(items, "POS")))
                .as("EFT, CASH_VOUCHER and POS transactions of %s", username)
                .containsExactly(eft, voucher, pos);
        Await.until(username + " has a categorised transaction", ARRIVAL_TIMEOUT,
                () -> QueryApi.allTransactions(userToken).stream()
                        .anyMatch(item -> CATEGORISED.equals(item.path("categorisationStatus").asString())));
    }

    @Test
    @Order(3)
    void step3TheTaxonomyListsEveryGroupWithItsCategoriesAndOnlyTransfersIsExcludedFromSpend() {
        JsonNode groups = QueryApi.read(token, "/categories").path("groups");

        List<String> excluded = new ArrayList<>();
        assertThat(groups).as("groups of the taxonomy").isNotEmpty().allSatisfy(group -> {
            assertThat(group.path("code").asString()).isNotBlank();
            assertThat(group.path("name").asString()).isNotBlank();
            assertThat(group.path("categories")).isNotEmpty().allSatisfy(category -> {
                assertThat(category.path("code").asString()).isNotBlank();
                assertThat(category.path("name").asString()).isNotBlank();
                if (category.path("excludedFromSpend").asBoolean()) {
                    excluded.add(category.path("code").asString());
                }
            });
        });
        assertThat(excluded).as("categories excluded from spend").containsExactly("TRANSFERS");
    }

    @Test
    @Order(4)
    void step4EachAggregateAnswersForTheYearToDate() {
        LocalDate to = LocalDate.now(BUSINESS_ZONE);
        // As the README says: early in January, start in last year so the range holds the demo data.
        LocalDate from = to.getDayOfYear() <= EARLY_JANUARY ? to.minusDays(MAX_RANGE_DAYS - 1L) : to.withDayOfYear(1);
        String range = "from=" + from + "&to=" + to;

        JsonNode cashFlow = QueryApi.read(token, "/aggregates/cash-flow?" + range + "&granularity=month");
        JsonNode byCategory = QueryApi.read(token, "/aggregates/spend/by-category?" + range);
        JsonNode byPeriod = QueryApi.read(token, "/aggregates/spend/by-period?" + range + "&granularity=month");
        JsonNode bySource = QueryApi.read(token, "/aggregates/spend/by-source?" + range);

        assertThat(cashFlow.path("currencies")).as("cash flow").isNotEmpty()
                .allSatisfy(block -> assertThat(block.path("periods")).isNotEmpty());
        assertThat(byCategory.path("currencies")).as("spend by category").isNotEmpty()
                .allSatisfy(block -> assertThat(block.path("groups")).isNotEmpty());
        assertThat(byPeriod.path("currencies")).as("spend by period").isNotEmpty()
                .allSatisfy(block -> assertThat(block.path("periods")).isNotEmpty());
        assertThat(bySource.path("currencies")).as("spend by source").isNotEmpty()
                .allSatisfy(block -> assertThat(block.path("sources")).isNotEmpty());
    }

    @Test
    @Order(5)
    void step5AnOverrideToTransfersTakesTheDebitOutOfItsDaysSpend() {
        JsonNode debit = QueryApi.read(token, "/transactions?direction=DEBIT&status=CATEGORISED&groupCode=OPERATING&limit=1")
                .path("items").path(0);
        assertThat(debit.isMissingNode()).as("a categorised OPERATING debit of %s to override", USER).isFalse();
        String id = debit.path("id").asString();
        String currency = debit.path("currency").asString();
        // transactedAt carries the business zone's offset, so its local date is the business date.
        String day = debit.path("transactedAt").asString().substring(0, 10);
        String range = "from=" + day + "&to=" + day;
        // Nothing of that day may still move between categories while the totals are compared.
        Await.until("no transaction of " + day + " awaits categorisation", DEADLINE,
                () -> QueryApi.read(token, "/transactions?status=" + PENDING + "&" + range + "&limit=1")
                        .path("items").isEmpty());
        BigDecimal before = totalSpend(QueryApi.read(token, "/aggregates/spend/by-category?" + range), currency);

        HttpResponse<String> overridden = Stack.putJson(Stack.queryApi() + "/transactions/" + id + "/category",
                "{\"categoryCode\":\"TRANSFERS\"}", Stack.bearer(token));

        assertThat(overridden.statusCode()).as("PUT /transactions/{id}/category: %s", overridden.body()).isEqualTo(200);
        JsonNode transaction = Stack.json(overridden);
        assertThat(transaction.path("categorisationStatus").asString()).isEqualTo("OVERRIDDEN");
        assertThat(transaction.path("category").path("code").asString()).isEqualTo("TRANSFERS");
        BigDecimal after = totalSpend(QueryApi.read(token, "/aggregates/spend/by-category?" + range), currency);
        assertThat(before.subtract(after)).as("%s totalSpend of %s drops by the overridden amount", currency, day)
                .isEqualByComparingTo(new BigDecimal(debit.path("amount").asString()));
    }

    @Test
    @Order(6)
    void step6ASyncIsAcceptedAtOnceAndFollowedToComplete() {
        // An earlier class may have healed POS without waiting for its breaker to close.
        Await.until("POS breaker is reported closed", DEADLINE, () -> Prometheus.breakerState("pos", "closed") == 1);
        JsonNode sync = Syncs.awaitEnd(token, Syncs.location(Syncs.request(token)));

        assertThat(sync.path("status").asString()).as("sync %s", sync).isEqualTo("COMPLETE");
        assertThat(sync.path("sources")).hasSize(MockSources.SOURCES.size()).allSatisfy(source ->
                assertThat(source.path("status").asString()).as("%s", source).isEqualTo("DONE"));
    }

    @Test
    @Order(7)
    void step7WithPosFailedTheOtherSourcesKeepFlowingAndPosCatchesUpOnceHealed() {
        // A past time no other run or class used: it tells this step's records apart.
        Instant transactedAt = Instant.now().minus(Duration.ofDays(4)).truncatedTo(ChronoUnit.SECONDS);
        MockSources.fail(FAILED);
        try {
            MockSources.emitForEverySource(customerId, 1, transactedAt);
            Await.until("CARD, EFT and CASH_VOUCHER records emitted while POS fails are listed", DEADLINE,
                    () -> HEALTHY.stream().allMatch(source -> listed(source, transactedAt) == 1));
            assertThat(listed(FAILED, transactedAt)).as("POS records while POS fails").isZero();
        } finally {
            MockSources.heal(FAILED);
        }

        Await.until("the POS record appears once POS is healed", DEADLINE, () -> listed(FAILED, transactedAt) == 1);
        Await.until("POS breaker is reported closed", DEADLINE, () -> Prometheus.breakerState("pos", "closed") == 1);
    }

    @Test
    @Order(8)
    void step8WithTheCategoriserStoppedNewTransactionsAwaitCategorisationAndAreCategorisedOnceItIsBack() {
        Instant transactedAt = Instant.now().minus(Duration.ofDays(5)).truncatedTo(ChronoUnit.SECONDS);
        try {
            Stack.compose("stop", CATEGORISER);
            assertThat(Stack.compose("ps", "--status", "running", "--services")).as("running services")
                    .doesNotContain(CATEGORISER);
            // As the README: two EFT payments for the customer.
            MockSources.emit("EFT", customerId, EMITTED, transactedAt);

            Await.until("records emitted while the categoriser is stopped are listed", DEADLINE,
                    () -> emitted(transactedAt).size() == EMITTED);
            assertThat(emitted(transactedAt)).as("records listed while the categoriser is stopped")
                    .allSatisfy(item -> {
                        assertThat(item.path("categorisationStatus").asString()).isEqualTo(PENDING);
                        assertThat(item.path("category").isNull()).as("category awaiting categorisation").isTrue();
                        assertThat(item.path("group").isNull()).as("group awaiting categorisation").isTrue();
                    });
        } finally {
            Stack.compose("start", CATEGORISER);
        }

        Await.until("records emitted during the outage are categorised", DEADLINE,
                () -> emitted(transactedAt).stream()
                        .allMatch(item -> CATEGORISED.equals(item.path("categorisationStatus").asString())));
        List<JsonNode> items = QueryApi.allTransactions(token);
        assertThat(items).extracting(item -> item.path("id").asString()).as("each id exactly once")
                .doesNotHaveDuplicates();
        assertThat(emitted(transactedAt)).as("records of this step").hasSize(EMITTED)
                .allSatisfy(item -> {
                    assertThat(item.path("category").path("code").asString()).isNotBlank();
                    assertThat(item.path("group").path("code").asString()).isNotBlank();
                });
    }

    // --- Helpers ------------------------------------------------------------------------------------

    /**
     * Each transaction either awaits categorisation (no category nor group, never shown as
     * {@code UNCATEGORISED}) or is categorised with both; the categoriser decides which, and when.
     */
    private static void assertCategorisationIsConsistent(List<JsonNode> items) {
        assertThat(items).isNotEmpty().allSatisfy(item -> {
            assertThat(item.path("source").asString()).isIn(MockSources.SOURCES);
            assertThat(item.has("category")).as("category written, not omitted").isTrue();
            assertThat(item.has("group")).as("group written, not omitted").isTrue();
            String status = item.path("categorisationStatus").asString();
            assertThat(status).isIn(PENDING, CATEGORISED, "OVERRIDDEN");
            boolean pending = PENDING.equals(status);
            assertThat(item.path("category").isNull()).as("category is null exactly while PENDING").isEqualTo(pending);
            assertThat(item.path("group").isNull()).as("group is null exactly while PENDING").isEqualTo(pending);
            if (!pending) {
                assertThat(item.path("category").path("code").asString()).isNotBlank();
                assertThat(item.path("category").path("name").asString()).isNotBlank();
                assertThat(item.path("group").path("code").asString()).isNotBlank();
                assertThat(item.path("group").path("name").asString()).isNotBlank();
            }
        });
    }

    private static long count(List<JsonNode> items, String source) {
        return items.stream().filter(item -> source.equals(item.path("source").asString())).count();
    }

    private static BigDecimal totalSpend(JsonNode spend, String currency) {
        for (JsonNode block : spend.path("currencies")) {
            if (currency.equals(block.path("currency").asString())) {
                return new BigDecimal(block.path("totalSpend").asString());
            }
        }
        return BigDecimal.ZERO;
    }

    private long listed(String source, Instant transactedAt) {
        return MockSources.emitted(QueryApi.allTransactions(token), source, transactedAt).size();
    }

    /** This customer's records of every source at {@code transactedAt}, as the list shows them now. */
    private List<JsonNode> emitted(Instant transactedAt) {
        List<JsonNode> items = QueryApi.allTransactions(token);
        List<JsonNode> emitted = new ArrayList<>();
        for (String source : MockSources.SOURCES) {
            emitted.addAll(MockSources.emitted(items, source, transactedAt));
        }
        return emitted;
    }

    private static long mockCardTotal(String customerId) {
        HttpResponse<String> response =
                Stack.get(Stack.mockSources() + "/card/transactions?customerId=" + customerId + "&size=1");
        assertThat(response.statusCode()).as("mock card total").isEqualTo(200);
        return Stack.json(response).path("totalElements").asLong();
    }

    /** The customer's EFT records, following the mock's continuation tokens to the end. */
    private static long mockEftTotal(String customerId) {
        long total = 0;
        String after = null;
        while (true) {
            HttpResponse<String> response = Stack.get(Stack.mockSources() + "/eft/customers/" + customerId
                    + "/payments?limit=100" + (after == null ? "" : "&after=" + URLEncoder.encode(after, StandardCharsets.UTF_8)));
            assertThat(response.statusCode()).as("mock EFT batch").isEqualTo(200);
            JsonNode batch = Stack.json(response);
            if (batch.path("items").isEmpty()) {
                return total;
            }
            total += batch.path("items").size();
            after = batch.path("next").asString();
        }
    }

    /** The customer's cash-voucher events, following the mock's {@code lastSeq} to the end. */
    private static long mockVoucherTotal(String customerId) {
        long total = 0;
        long sinceSeq = 0;
        while (true) {
            HttpResponse<String> response = Stack.get(Stack.mockSources() + "/cash-vouchers/events?accountRef="
                    + customerId + "&sinceSeq=" + sinceSeq + "&max=500");
            assertThat(response.statusCode()).as("mock cash-voucher batch").isEqualTo(200);
            JsonNode batch = Stack.json(response);
            if (batch.path("events").isEmpty()) {
                return total;
            }
            total += batch.path("events").size();
            sinceSeq = batch.path("lastSeq").asLong();
        }
    }

    /** The customer's POS sales, following the mock's {@code Link rel="next"} to the end. */
    private static long mockPosTotal(String customerId) {
        long total = 0;
        String next = "/pos/merchants/" + customerId + "/sales?pageLimit=100";
        while (next != null) {
            HttpResponse<String> response = Stack.get(Stack.mockSources() + next);
            assertThat(response.statusCode()).as("mock POS page").isEqualTo(200);
            total += Stack.json(response).size();
            next = response.headers().firstValue("Link")
                    .map(NEXT_LINK::matcher)
                    .filter(Matcher::matches)
                    .map(matcher -> matcher.group(1))
                    .orElse(null);
        }
        return total;
    }
}
