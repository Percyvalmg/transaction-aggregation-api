package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Runs against a compose stack that is already up: every published service answers its probes.
 * Host ports are looked up by {@link Stack}.
 */
class SmokeIT {

    @ParameterizedTest(name = "{0} {2} is up")
    @CsvSource({
        "query-api, QUERY_API_PORT, liveness",
        "query-api, QUERY_API_PORT, readiness",
        "ingestion-service, INGESTION_SERVICE_PORT, liveness",
        "ingestion-service, INGESTION_SERVICE_PORT, readiness",
        "mock-sources, MOCK_SOURCES_PORT, liveness",
        "mock-sources, MOCK_SOURCES_PORT, readiness"
    })
    void probeReportsUp(String service, String portVariable, String probe) {
        String url = baseUrl(service, portVariable) + "/actuator/health/" + probe;

        HttpResponse<String> response = Stack.get(url);

        assertThat(response.statusCode()).as("%s", url).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
    }

    private static String baseUrl(String service, String portVariable) {
        return Stack.baseUrl(portVariable, switch (service) {
            case "query-api" -> "8080";
            case "ingestion-service" -> "8081";
            case "mock-sources" -> "8082";
            default -> throw new IllegalArgumentException("No default port for " + service);
        });
    }
}
