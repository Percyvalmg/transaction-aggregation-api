package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The compose stack the suite runs against, already up. Every setting is looked up the way compose
 * finds it: the process environment first, then the {@code .env} file at the repository root, then
 * the default of {@code compose.yaml}. Nothing here starts the stack; {@link #compose} runs whatever
 * command a test gives it, such as stopping and starting one service.
 *
 * <p>Tokens and passwords pass through this class but are never written to a message or a log.
 */
final class Stack {

    /** The repository root: the nearest directory, upwards, holding {@code compose.yaml}. */
    static final Path ROOT = findRoot(Path.of(""));

    private static final Map<String, String> DOT_ENV = readDotEnv(ROOT);

    private static final HttpClient HTTP =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration COMMAND_TIMEOUT = Duration.ofSeconds(60);

    private Stack() {}

    /** A setting from the environment, else {@code .env}, else {@code fallback}. */
    static String setting(String name, String fallback) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            value = DOT_ENV.get(name);
        }
        return value == null || value.isBlank() ? fallback : value;
    }

    /** A setting compose has no default for, such as a password. */
    static String required(String name) {
        String value = setting(name, null);
        if (value == null) {
            fail("%s is set neither in the environment nor in .env (cp .env.example .env)", name);
        }
        return value;
    }

    /** {@code http://<host>:<port>} of a published port; the host is {@code TXAGG_E2E_HOST} or localhost. */
    static String baseUrl(String portVariable, String defaultPort) {
        String host = setting("TXAGG_E2E_HOST", "localhost");
        return "http://" + host + ":" + setting(portVariable, defaultPort);
    }

    static String queryApi() {
        return baseUrl("QUERY_API_PORT", "8080");
    }

    static String ingestionService() {
        return baseUrl("INGESTION_SERVICE_PORT", "8081");
    }

    static String keycloak() {
        return baseUrl("KEYCLOAK_PORT", "8180");
    }

    static String mockSources() {
        return baseUrl("MOCK_SOURCES_PORT", "8082");
    }

    static String grafana() {
        return baseUrl("GRAFANA_PORT", "3000");
    }

    static HttpResponse<String> get(String url, Map<String, String> headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(REQUEST_TIMEOUT).GET();
        headers.forEach(request::header);
        return send(request.build());
    }

    static HttpResponse<String> get(String url) {
        return get(url, Map.of());
    }

    static HttpResponse<String> postForm(String url, Map<String, String> form) {
        String body = form.entrySet().stream()
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
        return send(HttpRequest.newBuilder(URI.create(url))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build());
    }

    static HttpResponse<String> postJson(String url, String json) {
        return postJson(url, json, Map.of());
    }

    static HttpResponse<String> postJson(String url, String json, Map<String, String> headers) {
        HttpRequest.Builder request = jsonRequest(url).POST(HttpRequest.BodyPublishers.ofString(json));
        headers.forEach(request::header);
        return send(request.build());
    }

    /** A {@code POST} without a body, such as {@code POST /syncs}. */
    static HttpResponse<String> post(String url, Map<String, String> headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                .timeout(REQUEST_TIMEOUT)
                .POST(HttpRequest.BodyPublishers.noBody());
        headers.forEach(request::header);
        return send(request.build());
    }

    static HttpResponse<String> putJson(String url, String json) {
        return putJson(url, json, Map.of());
    }

    static HttpResponse<String> putJson(String url, String json, Map<String, String> headers) {
        HttpRequest.Builder request = jsonRequest(url).PUT(HttpRequest.BodyPublishers.ofString(json));
        headers.forEach(request::header);
        return send(request.build());
    }

    static HttpResponse<String> delete(String url) {
        return delete(url, Map.of());
    }

    static HttpResponse<String> delete(String url, Map<String, String> headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(REQUEST_TIMEOUT).DELETE();
        headers.forEach(request::header);
        return send(request.build());
    }

    /** The {@code Authorization} header of a bearer token. */
    static Map<String, String> bearer(String token) {
        return Map.of("Authorization", "Bearer " + token);
    }

    private static HttpRequest.Builder jsonRequest(String url) {
        return HttpRequest.newBuilder(URI.create(url))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json");
    }

    static JsonNode json(HttpResponse<String> response) {
        return JsonMapper.shared().readTree(response.body());
    }

    /**
     * Runs {@code docker compose <arguments>} from the repository root and returns its output
     * lines. Fails, with the command's error output, when it exits non-zero.
     */
    static List<String> compose(String... arguments) {
        List<String> command = new ArrayList<>(List.of("docker", "compose"));
        command.addAll(List.of(arguments));
        Path out = null;
        Path err = null;
        try {
            // Both streams go to files, so a full pipe cannot block the process and the timeout holds.
            out = Files.createTempFile("txagg-e2e-compose", ".out");
            err = Files.createTempFile("txagg-e2e-compose", ".err");
            Process process = new ProcessBuilder(command)
                    .directory(ROOT.toFile())
                    .redirectOutput(out.toFile())
                    .redirectError(err.toFile())
                    .start();
            process.getOutputStream().close();
            if (!process.waitFor(COMMAND_TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                process.destroyForcibly();
                fail("docker compose %s did not finish within %s", arguments[0], COMMAND_TIMEOUT);
            }
            if (process.exitValue() != 0) {
                fail("docker compose %s exited with %d: %s",
                        arguments[0], process.exitValue(), Files.readString(err).strip());
            }
            return Files.readString(out).lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } finally {
            deleteQuietly(out);
            deleteQuietly(err);
        }
    }

    private static void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException _) {
            // A leftover temporary file does not affect the result.
        }
    }

    private static HttpResponse<String> send(HttpRequest request) {
        try {
            return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            // The URI holds no secret: tokens travel in headers, passwords in bodies.
            throw new UncheckedIOException(request.method() + " " + request.uri() + " failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static Path findRoot(Path start) {
        for (Path directory = start.toAbsolutePath(); directory != null; directory = directory.getParent()) {
            if (Files.exists(directory.resolve("compose.yaml"))) {
                return directory;
            }
        }
        throw new IllegalStateException("No compose.yaml above " + start.toAbsolutePath());
    }

    /** The {@code KEY=value} lines of {@code <root>/.env}; empty when there is none. */
    static Map<String, String> readDotEnv(Path root) {
        Path dotEnv = root.resolve(".env");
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
                values.put(trimmed.substring(0, equals).strip(), unquote(trimmed.substring(equals + 1).strip()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return values;
    }

    private static String unquote(String value) {
        boolean quoted = value.length() >= 2
                && (value.startsWith("\"") && value.endsWith("\"") || value.startsWith("'") && value.endsWith("'"));
        return quoted ? value.substring(1, value.length() - 1) : value;
    }
}
