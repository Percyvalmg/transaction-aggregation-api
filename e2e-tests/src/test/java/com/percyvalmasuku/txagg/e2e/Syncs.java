package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;
import java.util.function.Supplier;
import tools.jackson.databind.JsonNode;

/** {@code POST /syncs} and {@code GET /syncs/{id}} on {@code ingestion-service}'s host port. */
final class Syncs {

    private static final Duration DEADLINE = Duration.ofMinutes(2);

    private Syncs() {}

    static HttpResponse<String> request(String token) {
        return Stack.post(Stack.ingestionService() + "/syncs", Stack.bearer(token));
    }

    /** The {@code Location} of an accepted sync request. */
    static String location(HttpResponse<String> response) {
        assertThat(response.statusCode()).as("POST /syncs: %s", response.body()).isEqualTo(202);
        return response.headers().firstValue("Location").orElseThrow();
    }

    /** Polls {@code GET /syncs/{id}} until the sync is no longer in progress, and returns it. */
    static JsonNode awaitEnd(String token, String location) {
        Supplier<JsonNode> read = () -> {
            HttpResponse<String> response = Stack.get(Stack.ingestionService() + location, Stack.bearer(token));
            assertThat(response.statusCode()).as("GET %s: %s", location, response.body()).isEqualTo(200);
            return Stack.json(response);
        };
        Await.until("sync " + location + " ends", DEADLINE,
                () -> Set.of("COMPLETE", "PARTIAL", "FAILED").contains(read.get().path("status").asString()));
        return read.get();
    }
}
