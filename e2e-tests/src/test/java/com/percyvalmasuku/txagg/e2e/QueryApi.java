package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** {@code query-api} through its host port, called with a customer's token as the README does. */
final class QueryApi {

    private static final int PAGE_LIMIT = 200;

    private QueryApi() {}

    /** {@code GET <pathAndQuery>} with the token; asserts {@code 200} and returns the body. */
    static JsonNode read(String token, String pathAndQuery) {
        HttpResponse<String> response = get(token, pathAndQuery);
        assertThat(response.statusCode()).as("GET %s: %s", pathAndQuery, response.body()).isEqualTo(200);
        return Stack.json(response);
    }

    static HttpResponse<String> get(String token, String pathAndQuery) {
        return Stack.get(Stack.queryApi() + pathAndQuery,
                Map.of("Authorization", "Bearer " + token, "Accept", "application/json"));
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
            JsonNode page = read(token, "/transactions?limit=" + PAGE_LIMIT + filters
                    + (cursor == null ? "" : "&cursor=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8)));
            page.path("items").forEach(items::add);
            cursor = page.path("nextCursor").isNull() ? null : page.path("nextCursor").asString();
        } while (cursor != null);
        return items;
    }
}
