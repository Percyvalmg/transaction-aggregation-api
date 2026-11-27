package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.locks.LockSupport;
import tools.jackson.databind.JsonNode;

/**
 * The metrics the services export over OTLP, read as an operator reads them: PromQL through
 * Grafana's Prometheus datasource proxy on the published Grafana port (anonymous in
 * {@code otel-lgtm}). No actuator endpoint is involved.
 */
final class Prometheus {

    static final String API = "/api/datasources/proxy/uid/prometheus/api/v1";
    static final String DATASOURCE = API + "/query?query=";

    /** {@code txagg.ingestion.units}, as Prometheus names the OTLP counter. */
    static final String UNITS = "txagg_ingestion_units_total";

    /** {@code txagg.listener.records.dead.lettered} of categoriser-service and query-api. */
    static final String DEAD_LETTERED = "txagg_listener_records_dead_lettered_total";

    private static final int TRIES = 3;
    private static final Duration RETRY_PAUSE = Duration.ofSeconds(1);

    private Prometheus() {}

    /** The value of an instant {@code query} that sums to one series; 0 when it has none yet. */
    static double scalar(String query) {
        JsonNode result = result(query);
        if (result.isEmpty()) {
            return 0;
        }
        assertThat(result.size()).as("series of %s", query).isEqualTo(1);
        return Double.parseDouble(result.get(0).path("value").get(1).asString());
    }

    /** The value of each series an instant {@code query} returns, keyed by the series' labels. */
    static Map<String, Double> bySeries(String query) {
        Map<String, Double> values = new TreeMap<>();
        result(query).forEach(series -> values.put(series.path("metric").toString(),
                Double.parseDouble(series.path("value").get(1).asString())));
        return values;
    }

    /** How many series an instant {@code query} returns. */
    static int series(String query) {
        return result(query).size();
    }

    /** Every label name Prometheus holds. */
    static List<String> labelNames() {
        return strings(data(Stack.grafana() + API + "/labels", "Prometheus label names"));
    }

    /** Every value Prometheus holds of label {@code name}. */
    static List<String> labelValues(String name) {
        return strings(data(Stack.grafana() + API + "/label/" + URLEncoder.encode(name, StandardCharsets.UTF_8)
                + "/values", "Prometheus values of a label"));
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asString()));
        return values;
    }

    private static JsonNode result(String query) {
        return data(Stack.grafana() + DATASOURCE + URLEncoder.encode(query, StandardCharsets.UTF_8),
                "Prometheus query " + query).path("result");
    }

    private static JsonNode data(String url, String what) {
        HttpResponse<String> response = Stack.get(url);
        // A passing error of the backend (a 404 was seen once) is tried again before it fails the test.
        for (int retry = 1; retry < TRIES && response.statusCode() != 200; retry++) {
            LockSupport.parkNanos(RETRY_PAUSE.toNanos());
            response = Stack.get(url);
        }
        assertThat(response.statusCode())
                .as("%s through Grafana answered %s", what, response.body())
                .isEqualTo(200);
        return Stack.json(response).path("data");
    }

    /** Ingestion units of {@code source} that ended with any of {@code outcomes} (a regex alternation). */
    static double units(String source, String outcomes) {
        return scalar("sum(" + UNITS + "{job=\"ingestion-service\",source=\"" + source + "\",outcome=~\""
                + outcomes + "\"})");
    }

    /** 1 when the named Resilience4j circuit breaker is in {@code state}, else 0. */
    static double breakerState(String name, String state) {
        return scalar("max(resilience4j_circuitbreaker_state{job=\"ingestion-service\",name=\"" + name
                + "\",state=\"" + state + "\"})");
    }
}
