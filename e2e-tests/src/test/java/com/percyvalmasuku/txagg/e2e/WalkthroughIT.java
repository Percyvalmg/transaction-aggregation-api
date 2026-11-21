package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

/**
 * The README walkthrough, as a reviewer runs it: a token from Keycloak through its host address,
 * then {@code GET /transactions} on {@code query-api}. The suite makes no ingestion request: card,
 * EFT, cash-voucher and POS records reach the API through the mock, the scheduled ingestion, the outbox, Kafka and the
 * read model on their own.
 *
 * <p>Needs the stack started with {@code compose.e2e.yaml}: with the mock's generator off, each
 * customer's card, EFT, cash-voucher and POS totals change only through the suite's own emits, which
 * this class reads live from the mock, and the API must reach exactly their sum.
 */
class WalkthroughIT {

    /** The poll interval is 30 s; two rounds and the relay fit well inside this. */
    private static final Duration ARRIVAL_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration POLL_PAUSE = Duration.ofSeconds(2);
    private static final int PAGE_LIMIT = 200;
    private static final Pattern NEXT_LINK = Pattern.compile("^<([^>]+)>; rel=\"next\"$");

    @Test
    void reviewerTokenFromTheHostIsAcceptedAndListsTransactionsThatGainACategory() {
        String token = Keycloak.userToken("demo-spaza");
        assertThat(Keycloak.claims(token).path("iss").asString())
                .as("issuer of the host-issued token")
                .isEqualTo(Keycloak.issuer());

        JsonNode page = null;
        Instant deadline = Instant.now().plus(ARRIVAL_TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            HttpResponse<String> response = listTransactions(token, null);
            assertThat(response.statusCode()).as("GET /transactions with the host-issued token").isEqualTo(200);
            page = Stack.json(response);
            if (hasACategorisedItem(page)) {
                break;
            }
            LockSupport.parkNanos(POLL_PAUSE.toNanos());
        }

        assertThat(page).isNotNull();
        List<JsonNode> items = new ArrayList<>();
        page.path("items").forEach(items::add);
        assertThat(items).as("transactions of demo-spaza after %s", ARRIVAL_TIMEOUT).isNotEmpty();
        assertCategorisationIsConsistent(items);
        assertThat(hasACategorisedItem(page))
                .as("categoriser-service and query-api categorise a transaction of demo-spaza within %s",
                        ARRIVAL_TIMEOUT)
                .isTrue();
    }

    private static boolean hasACategorisedItem(JsonNode page) {
        for (JsonNode item : page.path("items")) {
            if ("CATEGORISED".equals(item.path("categorisationStatus").asString())) {
                return true;
            }
        }
        return false;
    }

    @ParameterizedTest(name = "{0}: every card, EFT, cash-voucher and POS record reaches the API with no request")
    @ValueSource(strings = {"demo-spaza", "demo-salon", "demo-courier"})
    void everyRecordOfAllFourSourcesOfTheCustomerArrivesWithNoRequest(String username) {
        String token = Keycloak.userToken(username);
        String customerId = Keycloak.claims(token).path("customer_id").asString();
        assertThat(customerId).as("customer_id claim of %s", username).isNotBlank();
        long card = mockCardTotal(customerId);
        long eft = mockEftTotal(customerId);
        long voucher = mockVoucherTotal(customerId);
        long pos = mockPosTotal(customerId);
        assertThat(card).as("card records the mock holds for %s", username).isPositive();
        assertThat(eft).as("EFT records the mock holds for %s", username).isPositive();
        assertThat(voucher).as("cash-voucher records the mock holds for %s", username).isPositive();
        assertThat(pos).as("POS records the mock holds for %s", username).isPositive();
        long expected = card + eft + voucher + pos;

        List<JsonNode> items = List.of();
        Instant deadline = Instant.now().plus(ARRIVAL_TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            items = allTransactions(token);
            if (items.size() >= expected) {
                break;
            }
            LockSupport.parkNanos(POLL_PAUSE.toNanos());
        }

        if (items.size() != expected) {
            fail("customer %s (%s): the API lists %d transactions, the mock holds %d card, EFT, cash-voucher"
                            + " and POS records, after %s."
                            + " The stack must start on empty volumes with the generator off:"
                            + " docker compose down -v, then"
                            + " docker compose -f compose.yaml -f compose.e2e.yaml up --detach --wait",
                    username, customerId, items.size(), expected, ARRIVAL_TIMEOUT);
        }
        assertCategorisationIsConsistent(items);
        assertThat(items).extracting(item -> item.path("id").asString()).doesNotHaveDuplicates();
        assertThat(items.stream().filter(item -> "EFT".equals(item.path("source").asString())).count())
                .as("EFT transactions of %s", username)
                .isEqualTo(eft);
        assertThat(items.stream().filter(item -> "CASH_VOUCHER".equals(item.path("source").asString())).count())
                .as("CASH_VOUCHER transactions of %s", username)
                .isEqualTo(voucher);
        assertThat(items.stream().filter(item -> "POS".equals(item.path("source").asString())).count())
                .as("POS transactions of %s", username)
                .isEqualTo(pos);
    }

    /**
     * Each transaction either awaits categorisation (no category nor group, never shown as
     * {@code UNCATEGORISED}) or is categorised with both; the categoriser decides which, and when.
     */
    private static void assertCategorisationIsConsistent(List<JsonNode> items) {
        assertThat(items).isNotEmpty().allSatisfy(item -> {
            assertThat(item.path("source").asString()).isIn("CARD", "EFT", "CASH_VOUCHER", "POS");
            assertThat(item.has("category")).as("category written, not omitted").isTrue();
            assertThat(item.has("group")).as("group written, not omitted").isTrue();
            String status = item.path("categorisationStatus").asString();
            assertThat(status).isIn("PENDING", "CATEGORISED");
            boolean pending = "PENDING".equals(status);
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

    /** Every page of the customer's list, following {@code nextCursor} to the end. */
    static List<JsonNode> allTransactions(String token) {
        return allTransactions(token, "");
    }

    /**
     * Every page of the customer's list under {@code filters}, a query string such as
     * {@code &from=2026-11-01&to=2026-11-30} sent with every page, as a cursor requires.
     */
    static List<JsonNode> allTransactions(String token, String filters) {
        List<JsonNode> items = new ArrayList<>();
        String cursor = null;
        do {
            HttpResponse<String> response = listTransactions(token, filters, cursor);
            assertThat(response.statusCode()).as("GET /transactions").isEqualTo(200);
            JsonNode page = Stack.json(response);
            page.path("items").forEach(items::add);
            cursor = page.path("nextCursor").isNull() ? null : page.path("nextCursor").asString();
        } while (cursor != null);
        return items;
    }

    private static HttpResponse<String> listTransactions(String token, String cursor) {
        return listTransactions(token, "", cursor);
    }

    private static HttpResponse<String> listTransactions(String token, String filters, String cursor) {
        String url = Stack.queryApi() + "/transactions?limit=" + PAGE_LIMIT + filters
                + (cursor == null ? "" : "&cursor=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8));
        return Stack.get(url, Map.of("Authorization", "Bearer " + token, "Accept", "application/json"));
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
