package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

/**
 * The aggregates agree with the transaction list on the running stack (Story 4.4): for a demo
 * customer and one range, per currency, cash flow is the sum of the listed credits and debits, and
 * spend plus transfers plus amounts awaiting categorisation is the sum of the listed debits. The
 * four endpoints report the same spend totals.
 *
 * <p>Categorisation may still be moving: a check counts only when the list read before the
 * aggregates and the one read after them are the same, so the figures describe one state.
 */
class AggregatesMatchTransactionsIT {

    private static final Duration DEADLINE = Duration.ofMinutes(3);
    private static final int MAX_DAYS = 366;
    private static final String DEBIT = "DEBIT";
    private static final String CREDIT = "CREDIT";
    private static final String TRANSFERS = "TRANSFERS";
    private static final String PENDING = "PENDING";

    @ParameterizedTest(name = "{0}: aggregates equal the sums of the listed transactions per currency")
    @ValueSource(strings = {"demo-spaza", "demo-salon", "demo-courier"})
    void aggregatesEqualTheSumsOfTheListedTransactionsPerCurrency(String username) {
        String token = Keycloak.userToken(username);
        String range = range(WalkthroughIT.allTransactions(token));

        Await.until(username + "'s aggregates match the listed transactions over " + range, DEADLINE, () -> {
            List<JsonNode> before = WalkthroughIT.allTransactions(token, "&" + range);
            JsonNode cashFlow = aggregate(token, "/aggregates/cash-flow?" + range + "&granularity=month");
            Map<String, JsonNode> spend = Map.of(
                    "by-category", aggregate(token, "/aggregates/spend/by-category?" + range),
                    "by-period", aggregate(token, "/aggregates/spend/by-period?" + range + "&granularity=month"),
                    "by-source", aggregate(token, "/aggregates/spend/by-source?" + range));
            List<JsonNode> after = WalkthroughIT.allTransactions(token, "&" + range);
            if (!state(before).equals(state(after))) {
                return false;
            }
            assertThat(before).as("%s's transactions over %s", username, range).isNotEmpty();
            assertAgree(username, before, cashFlow, spend);
            return true;
        });
    }

    private static void assertAgree(String username, List<JsonNode> items, JsonNode cashFlow,
            Map<String, JsonNode> spend) {
        Set<String> currencies = items.stream()
                .map(item -> item.path("currency").asString())
                .collect(Collectors.toCollection(TreeSet::new));
        assertThat(blocks(cashFlow).keySet()).as("%s's cash-flow currencies", username).isEqualTo(currencies);
        spend.forEach((endpoint, body) -> assertThat(currencies).as("%s's %s currencies", username, endpoint)
                .containsAll(blocks(body).keySet()));

        for (String currency : currencies) {
            List<JsonNode> listed = items.stream()
                    .filter(item -> item.path("currency").asString().equals(currency))
                    .toList();
            List<JsonNode> debits = listed.stream().filter(item -> DEBIT.equals(item.path("direction").asString()))
                    .toList();
            BigDecimal credits = sum(listed.stream().filter(item -> CREDIT.equals(item.path("direction").asString()))
                    .toList());
            BigDecimal debited = sum(debits);
            BigDecimal transfers = sum(debits.stream()
                    .filter(item -> TRANSFERS.equals(item.path("category").path("code").asString()))
                    .toList());
            BigDecimal pending = sum(debits.stream()
                    .filter(item -> PENDING.equals(item.path("categorisationStatus").asString()))
                    .toList());
            String as = username + " " + currency;

            JsonNode flow = blocks(cashFlow).get(currency);
            assertThat(amount(flow, "inflow")).as("%s inflow = listed credits", as).isEqualByComparingTo(credits);
            assertThat(amount(flow, "outflow")).as("%s outflow = listed debits", as).isEqualByComparingTo(debited);
            assertThat(amount(flow, "net")).as("%s net", as).isEqualByComparingTo(credits.subtract(debited));

            spend.forEach((endpoint, body) -> {
                JsonNode block = blocks(body).get(currency);
                BigDecimal totalSpend = block == null ? BigDecimal.ZERO : amount(block, "totalSpend");
                BigDecimal awaiting = block == null ? BigDecimal.ZERO : amount(block, "awaitingCategorisation");
                assertThat(awaiting).as("%s %s awaiting = listed pending debits", as, endpoint)
                        .isEqualByComparingTo(pending);
                assertThat(totalSpend.add(transfers).add(awaiting))
                        .as("%s %s spend + transfers + awaiting = listed debits", as, endpoint)
                        .isEqualByComparingTo(debited);
            });
        }
    }

    /** {@code from=…&to=…}: the business dates of the listed transactions, at most 366 days to the last. */
    private static String range(List<JsonNode> items) {
        assertThat(items).as("listed transactions").isNotEmpty();
        // transactedAt carries the business zone's offset, so its local date is the business date.
        TreeSet<LocalDate> dates = items.stream()
                .map(item -> OffsetDateTime.parse(item.path("transactedAt").asString()).toLocalDate())
                .collect(Collectors.toCollection(TreeSet::new));
        LocalDate to = dates.last();
        LocalDate earliest = to.minusDays(MAX_DAYS - 1L);
        LocalDate from = dates.first();
        return "from=" + (from.isBefore(earliest) ? earliest : from) + "&to=" + to;
    }

    /** What the aggregates depend on: each transaction's id, status and category. */
    private static Set<String> state(List<JsonNode> items) {
        return items.stream()
                .map(item -> item.path("id").asString() + " " + item.path("categorisationStatus").asString() + " "
                        + item.path("category").path("code").asString())
                .collect(Collectors.toSet());
    }

    private static JsonNode aggregate(String token, String pathAndQuery) {
        HttpResponse<String> response = Stack.get(Stack.queryApi() + pathAndQuery,
                Map.of("Authorization", "Bearer " + token, "Accept", "application/json"));
        assertThat(response.statusCode()).as("GET %s", pathAndQuery).isEqualTo(200);
        return Stack.json(response);
    }

    private static Map<String, JsonNode> blocks(JsonNode body) {
        Map<String, JsonNode> blocks = new TreeMap<>();
        body.path("currencies").forEach(block -> blocks.put(block.path("currency").asString(), block));
        return blocks;
    }

    private static BigDecimal sum(List<JsonNode> items) {
        return items.stream()
                .map(item -> new BigDecimal(item.path("amount").asString()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal amount(JsonNode node, String field) {
        return new BigDecimal(node.path(field).asString());
    }
}
