package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.locks.LockSupport;
import tools.jackson.databind.JsonNode;

/**
 * The metrics the services export over OTLP, read as an operator reads them: PromQL through
 * Grafana's Prometheus datasource proxy on the published Grafana port (anonymous in
 * {@code otel-lgtm}). No actuator endpoint is involved.
 */
final class Prometheus {

    static final String DATASOURCE = "/api/datasources/proxy/uid/prometheus/api/v1/query?query=";

    /** {@code txagg.ingestion.units}, as Prometheus names the OTLP counter. */
    static final String UNITS = "txagg_ingestion_units_total";

    private static final int TRIES = 3;
    private static final Duration RETRY_PAUSE = Duration.ofSeconds(1);

    private Prometheus() {}

    /** The value of an instant {@code query} that sums to one series; 0 when it has none yet. */
    static double scalar(String query) {
        String url = Stack.grafana() + DATASOURCE + URLEncoder.encode(query, StandardCharsets.UTF_8);
        HttpResponse<String> response = Stack.get(url);
        // A passing error of the backend (a 404 was seen once) is tried again before it fails the test.
        for (int retry = 1; retry < TRIES && response.statusCode() != 200; retry++) {
            LockSupport.parkNanos(RETRY_PAUSE.toNanos());
            response = Stack.get(url);
        }
        assertThat(response.statusCode())
                .as("Prometheus query through Grafana: %s answered %s", query, response.body())
                .isEqualTo(200);
        JsonNode result = Stack.json(response).path("data").path("result");
        if (result.isEmpty()) {
            return 0;
        }
        assertThat(result.size()).as("series of %s", query).isEqualTo(1);
        return Double.parseDouble(result.get(0).path("value").get(1).asString());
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
