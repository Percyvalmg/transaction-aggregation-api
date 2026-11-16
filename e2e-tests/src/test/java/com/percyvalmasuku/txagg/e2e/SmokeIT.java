package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Runs against a compose stack that is already up. Each host port is looked up the way compose
 * finds it: the process environment first, then the {@code .env} file at the repository root, then
 * the default of {@code compose.yaml}.
 */
class SmokeIT {

    private static final Map<String, String> DOT_ENV = readDotEnv(Path.of(""));

    private static final HttpClient HTTP =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @ParameterizedTest(name = "{0} {2} is up")
    @CsvSource({
        "query-api, QUERY_API_PORT, liveness",
        "query-api, QUERY_API_PORT, readiness",
        "ingestion-service, INGESTION_SERVICE_PORT, liveness",
        "ingestion-service, INGESTION_SERVICE_PORT, readiness",
        "mock-sources, MOCK_SOURCES_PORT, liveness",
        "mock-sources, MOCK_SOURCES_PORT, readiness"
    })
    void probeReportsUp(String service, String portVariable, String probe) throws Exception {
        URI uri = URI.create(baseUrl(service, portVariable) + "/actuator/health/" + probe);

        HttpResponse<String> response = HTTP.send(
                HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).GET().build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).as("%s", uri).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
    }

    private static String baseUrl(String service, String portVariable) {
        String host = System.getenv().getOrDefault("TXAGG_E2E_HOST", "localhost");
        String port = System.getenv(portVariable);
        if (port == null || port.isBlank()) {
            port = DOT_ENV.get(portVariable);
        }
        if (port == null || port.isBlank()) {
            port = defaultPort(service);
        }
        return "http://" + host + ":" + port;
    }

    /** The {@code KEY=value} lines of the repository-root {@code .env}; empty when there is none. */
    static Map<String, String> readDotEnv(Path start) {
        for (Path directory = start.toAbsolutePath(); directory != null; directory = directory.getParent()) {
            if (!Files.exists(directory.resolve("compose.yaml"))) {
                continue;
            }
            Path dotEnv = directory.resolve(".env");
            if (!Files.isRegularFile(dotEnv)) {
                return Map.of();
            }
            Map<String, String> values = new HashMap<>();
            try {
                for (String line : Files.readAllLines(dotEnv)) {
                    String trimmed = line.strip();
                    int equals = trimmed.indexOf('=');
                    if (trimmed.startsWith("#") || equals < 1) {
                        continue;
                    }
                    String value = trimmed.substring(equals + 1).strip();
                    if (value.length() >= 2
                            && (value.startsWith("\"") && value.endsWith("\"")
                                    || value.startsWith("'") && value.endsWith("'"))) {
                        value = value.substring(1, value.length() - 1);
                    }
                    values.put(trimmed.substring(0, equals).strip(), value);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return values;
        }
        return Map.of();
    }

    private static String defaultPort(String service) {
        return switch (service) {
            case "query-api" -> "8080";
            case "ingestion-service" -> "8081";
            case "mock-sources" -> "8082";
            default -> throw new IllegalArgumentException("No default port for " + service);
        };
    }
}
