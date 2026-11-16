package com.percyvalmasuku.txagg.mocks;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The fourth deployable starts on its own: health and JSON logs, no database and no Kafka. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "management.otlp.metrics.export.enabled=false",
            "management.tracing.export.otlp.enabled=false"
        })
@ExtendWith(OutputCaptureExtension.class)
class MockSourcesApplicationTest {

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    private int port;

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/health/liveness", "/actuator/health/readiness"})
    void probeIsUp(String path) throws Exception {
        HttpResponse<String> response = get(path);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "/actuator",
        "/actuator/health",
        "/actuator/info",
        "/actuator/env",
        "/actuator/metrics",
        "/%61ctuator/health",
        "/actuator/%68ealth",
        "/actuator;x=1/health",
        "/actuator/health;x=1",
        "/actuator/health/readiness/",
        "//actuator/health"
    })
    void noOtherActuatorPathAnswers(String path) throws Exception {
        assertThat(get(path).statusCode()).as(path).isEqualTo(404);
    }

    @Test
    void logLinesAreStructuredJson(CapturedOutput output) {
        String marker = "mock-sources-test-" + UUID.randomUUID();
        LoggerFactory.getLogger(MockSourcesApplicationTest.class).info(marker);

        // The capture starts before the application does: the test harness writes plain lines until
        // Spring Boot configures logging. From the application's first line on, every line is JSON.
        List<JsonNode> lines = output.getOut()
                .lines()
                .filter(line -> !line.isBlank())
                .dropWhile(line -> !line.startsWith("{"))
                .map(line -> {
                    try {
                        return JsonMapper.shared().readTree(line);
                    } catch (RuntimeException e) {
                        throw new AssertionError("Not a JSON line: " + line, e);
                    }
                })
                .toList();

        assertThat(lines).isNotEmpty().allMatch(JsonNode::isObject, "is a JSON object");
        JsonNode json = lines.stream()
                .filter(line -> line.path("message").asString("").equals(marker))
                .findFirst()
                .orElseThrow();

        assertThat(json.path("message").asString()).isEqualTo(marker);
        assertThat(json.at("/service/name").asString()).isEqualTo("mock-sources");
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HTTP.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
