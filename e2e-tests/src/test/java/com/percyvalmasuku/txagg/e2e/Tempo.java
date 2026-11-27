package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;

/**
 * The traces the services export over OTLP, read as an operator reads them: Grafana's Tempo
 * datasource proxy on the published Grafana port (anonymous in {@code otel-lgtm}), the same search
 * and trace endpoints the Explore view calls.
 */
final class Tempo {

    static final String DATASOURCE = "/api/datasources/proxy/uid/tempo/api";

    private static final int TRIES = 3;

    private Tempo() {}

    /** One exported span: its service, name, kind, ids (hex) and string attributes. */
    record Span(
            String service,
            String name,
            String kind,
            String spanId,
            String parentSpanId,
            Map<String, String> attributes,
            String statusMessage) {

        String attribute(String key) {
            return attributes.get(key);
        }

        /** Every text the span exports: its name, attribute values and status message. */
        List<String> texts() {
            List<String> texts = new ArrayList<>(attributes.values());
            texts.add(name);
            if (statusMessage != null) {
                texts.add(statusMessage);
            }
            return texts;
        }
    }

    /** The ids (hex) of the traces matching the TraceQL {@code query} between {@code from} and now. */
    static List<String> search(String query, Instant from, int limit) {
        return search(query, from, Instant.now().plusSeconds(1), limit);
    }

    /**
     * The ids (hex) of at most {@code limit} traces matching the TraceQL {@code query} between
     * {@code from} and {@code to} (whole seconds).
     */
    static List<String> search(String query, Instant from, Instant to, int limit) {
        String url = Stack.grafana() + DATASOURCE + "/search?q=" + encode(query)
                + "&start=" + from.getEpochSecond()
                + "&end=" + to.getEpochSecond()
                + "&limit=" + limit
                + "&spss=1";
        JsonNode traces = Stack.json(ok(url, "Tempo search " + query)).path("traces");
        List<String> ids = new ArrayList<>();
        traces.forEach(trace -> ids.add(trace.path("traceID").asString()));
        return ids;
    }

    /** Every span of the trace, as Tempo holds it now. */
    static List<Span> trace(String traceId) {
        JsonNode trace = Stack.json(ok(Stack.grafana() + DATASOURCE + "/traces/" + traceId, "Tempo trace"));
        JsonNode batches = trace.path(trace.has("batches") ? "batches" : "resourceSpans");
        List<Span> spans = new ArrayList<>();
        for (JsonNode batch : batches) {
            String service = attributes(batch.path("resource").path("attributes")).get("service.name");
            JsonNode scopes = batch.path(batch.has("scopeSpans") ? "scopeSpans" : "instrumentationLibrarySpans");
            for (JsonNode scope : scopes) {
                for (JsonNode span : scope.path("spans")) {
                    JsonNode status = span.path("status").path("message");
                    Map<String, String> attributes = attributes(span.path("attributes"));
                    // Events (an exception's message, say) are exported text too.
                    int event = 0;
                    for (JsonNode exported : span.path("events")) {
                        event++;
                        for (Map.Entry<String, String> attribute : attributes(exported.path("attributes")).entrySet()) {
                            attributes.put("event" + event + "." + attribute.getKey(), attribute.getValue());
                        }
                    }
                    spans.add(new Span(
                            service,
                            span.path("name").asString(),
                            span.path("kind").asString(),
                            hex(span.path("spanId").asString()),
                            hex(span.path("parentSpanId").asString("")),
                            attributes,
                            status.isMissingNode() ? null : status.asString()));
                }
            }
        }
        return spans;
    }

    /** The services that exported a span of the trace. */
    static List<String> services(List<Span> spans) {
        return spans.stream().map(Span::service).distinct().sorted().toList();
    }

    private static Map<String, String> attributes(JsonNode attributes) {
        Map<String, String> values = new TreeMap<>();
        for (JsonNode attribute : attributes) {
            JsonNode value = attribute.path("value");
            String text = value.properties().stream()
                    .map(entry -> entry.getValue().isValueNode() ? entry.getValue().asString() : entry.getValue().toString())
                    .collect(Collectors.joining(","));
            values.put(attribute.path("key").asString(), text);
        }
        return values;
    }

    /** Tempo's JSON carries ids in base64; empty for no id. */
    private static String hex(String base64) {
        return base64.isEmpty() ? "" : HexFormat.of().formatHex(Base64.getDecoder().decode(base64));
    }

    private static HttpResponse<String> ok(String url, String what) {
        HttpResponse<String> response = Stack.get(url);
        // A passing error of the backend is tried again before it fails the test.
        for (int retry = 1; retry < TRIES && response.statusCode() != 200; retry++) {
            LockSupport.parkNanos(1_000_000_000L);
            response = Stack.get(url);
        }
        assertThat(response.statusCode()).as("%s through Grafana answered %s", what, response.body()).isEqualTo(200);
        return response;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
