package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

/**
 * The demo data shows what categorisation does: once a demo customer's transactions of all four
 * sources are categorised, grouped by category they fall into several categories across more than
 * one group, every source has a transaction that is not {@code UNCATEGORISED}, and at least one is
 * {@code UNCATEGORISED}, so the fallback is visible. The suite's own emits come from the same
 * generators as the start-up data, so they never change the outcome.
 */
class DemoCategoriesIT {

    private static final String UNCATEGORISED = "UNCATEGORISED";
    private static final int SEVERAL = 3;
    private static final Duration DEADLINE = Duration.ofMinutes(3);

    @ParameterizedTest(name = "{0}: categorised demo data spans several categories, groups and the fallback")
    @ValueSource(strings = {"demo-spaza", "demo-salon", "demo-courier"})
    void aDemoCustomersCategorisedTransactionsFallIntoSeveralCategoriesAndShowTheFallback(String username) {
        String token = Keycloak.userToken(username);
        Await.until(username + "'s categorised transactions span several categories and groups", DEADLINE, () -> {
            assertSpread(username, categorised(WalkthroughIT.allTransactions(token)));
            return true;
        });
    }

    private static List<JsonNode> categorised(List<JsonNode> items) {
        return items.stream()
                .filter(item -> "CATEGORISED".equals(item.path("categorisationStatus").asString()))
                .toList();
    }

    private static void assertSpread(String username, List<JsonNode> categorised) {
        Map<String, Long> byCategory = categorised.stream()
                .collect(Collectors.groupingBy(item -> item.path("category").path("code").asString(),
                        Collectors.counting()));
        // The fallback's own group does not count towards the spread.
        Set<String> groups = categorised.stream()
                .map(item -> item.path("group").path("code").asString())
                .filter(group -> !UNCATEGORISED.equals(group))
                .collect(Collectors.toSet());
        Set<String> sourcesWithACategory = categorised.stream()
                .filter(item -> !UNCATEGORISED.equals(item.path("category").path("code").asString()))
                .map(item -> item.path("source").asString())
                .collect(Collectors.toSet());

        assertThat(byCategory).as("%s's categorised transactions by category", username)
                .containsKey(UNCATEGORISED)
                // Several besides the fallback.
                .hasSizeGreaterThan(SEVERAL);
        assertThat(groups).as("groups of %s's categorised transactions", username).hasSizeGreaterThan(1);
        assertThat(sourcesWithACategory).as("sources of %s with a transaction not %s", username, UNCATEGORISED)
                .containsExactlyInAnyOrderElementsOf(MockSources.SOURCES);
    }
}
