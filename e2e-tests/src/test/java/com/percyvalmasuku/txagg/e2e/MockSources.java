package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** The mock sources' admin endpoints, and how the suite finds the records it emitted there. */
final class MockSources {

    static final List<String> SOURCES = List.of("CARD", "EFT", "CASH_VOUCHER", "POS");

    private MockSources() {}

    /** Appends {@code count} new records of {@code source} for the customer, all at {@code transactedAt}. */
    static void emit(String source, String customerId, int count, Instant transactedAt) {
        HttpResponse<String> emitted = Stack.postJson(Stack.mockSources() + "/admin/emit",
                "{\"source\":\"" + source + "\",\"customerId\":\"" + customerId + "\",\"count\":" + count
                        + ",\"transactedAt\":\"" + transactedAt + "\"}");
        assertThat(emitted.statusCode()).as("emit %s", source).isEqualTo(200);
    }

    /** Emits {@code count} records of every source for the customer at {@code transactedAt}. */
    static void emitForEverySource(String customerId, int count, Instant transactedAt) {
        for (String source : SOURCES) {
            emit(source, customerId, count, transactedAt);
        }
    }

    /** Fails every request to {@code source}, as the README's {@code PUT …/faults {"errorRate":1}}. */
    static void fail(String source) {
        HttpResponse<String> response = Stack.putJson(faults(source), "{\"errorRate\":1}");
        assertThat(response.statusCode()).as("PUT %s faults", source).isEqualTo(200);
    }

    /** Heals {@code source}: back to normal. */
    static void heal(String source) {
        HttpResponse<String> response = Stack.delete(faults(source));
        assertThat(response.statusCode()).as("DELETE %s faults", source).isEqualTo(200);
    }

    /** The listed transactions of {@code source} at {@code transactedAt}: a run's own emits. */
    static List<JsonNode> emitted(List<JsonNode> items, String source, Instant transactedAt) {
        return items.stream()
                .filter(item -> source.equals(item.path("source").asString()))
                .filter(item -> OffsetDateTime.parse(item.path("transactedAt").asString()).toInstant()
                        .equals(transactedAt))
                .toList();
    }

    private static String faults(String source) {
        return Stack.mockSources() + "/admin/sources/" + source + "/faults";
    }
}
