package com.percyvalmasuku.txagg.ingestion;

import com.github.dockerjava.api.exception.NotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The packaged {@code mock-sources} image compose runs, never a stub, with its background generator
 * off so each test knows exactly which records exist. The image comes from the preceding
 * {@code docker compose build} step of the build order; it is not built inside Maven.
 */
final class MockSources implements AutoCloseable {

    private static final HttpClient HTTP =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private final GenericContainer<?> container;

    private MockSources(String image) {
        container = new GenericContainer<>(image)
                .withEnv("TXAGG_MOCK_GENERATOR_ENABLED", "false")
                .withEnv("JAVA_OPTS", "-XX:MaxRAMPercentage=70")
                .withEnv("MANAGEMENT_OTLP_METRICS_EXPORT_ENABLED", "false")
                .withEnv("MANAGEMENT_TRACING_EXPORT_OTLP_ENABLED", "false")
                .withExposedPorts(8080)
                .waitingFor(Wait.forHttp("/actuator/health/readiness").forStatusCode(200)
                        .withStartupTimeout(Duration.ofMinutes(2)));
        container.start();
    }

    /** Starts the image named in {@code compose.yaml}; fails with the build step when it is missing. */
    static MockSources start() {
        String image = ComposeFile.image("mock-sources");
        try {
            DockerClientFactory.instance().client().inspectImageCmd(image).exec();
        } catch (NotFoundException e) {
            throw new IllegalStateException(
                    "Image " + image + " not found: run `docker compose build mock-sources` first", e);
        }
        return new MockSources(image);
    }

    URI baseUrl() {
        return URI.create("http://" + container.getHost() + ":" + container.getMappedPort(8080));
    }

    /**
     * {@code POST /admin/emit}: appends {@code count} records of a source; returns their ids.
     *
     * @param source the mock's source name, such as {@code CARD}, {@code EFT}, {@code CASH_VOUCHER} or {@code POS}
     */
    List<String> emit(String source, UUID customerId, int count) {
        String body = "{\"source\":\"" + source + "\",\"customerId\":\"" + customerId + "\",\"count\":" + count + "}";
        HttpRequest request = HttpRequest.newBuilder(baseUrl().resolve("/admin/emit"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try {
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("emit answered " + response.statusCode());
            }
            List<String> ids = new ArrayList<>();
            JsonMapper.shared().readTree(response.body()).path("transactionIds")
                    .forEach(id -> ids.add(id.asString()));
            return ids;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * {@code PUT /admin/sources/{source}/faults}: replaces the source's faults; a field left out is
     * normal.
     *
     * @param faults a JSON object such as {@code {"failNext":3}} or {@code {"hang":true}}
     */
    void setFaults(String source, String faults) {
        send(HttpRequest.newBuilder(faultsUri(source))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(faults))
                .build());
    }

    /** {@code DELETE /admin/sources/{source}/faults}: back to normal; releases hung requests. */
    void resetFaults(String source) {
        send(HttpRequest.newBuilder(faultsUri(source)).timeout(Duration.ofSeconds(10)).DELETE().build());
    }

    /** {@code DELETE} for each of the four sources. */
    void resetAllFaults() {
        for (String source : List.of("CARD", "EFT", "CASH_VOUCHER", "POS")) {
            resetFaults(source);
        }
    }

    /** {@code GET /admin/sources/{source}/faults}: the source's current faults. */
    JsonNode faults(String source) {
        return JsonMapper.shared().readTree(send(
                HttpRequest.newBuilder(faultsUri(source)).timeout(Duration.ofSeconds(10)).GET().build()));
    }

    /** How many of the source's next requests the mock will still fail. */
    int failNext(String source) {
        return faults(source).path("failNext").intValue();
    }

    private URI faultsUri(String source) {
        return baseUrl().resolve("/admin/sources/" + source + "/faults");
    }

    /** The {@code next} token the EFT source returns once the customer is read to the end. */
    String eftEnd(UUID customerId) {
        String after = null;
        for (int batch = 0; batch < 1000; batch++) {
            String query = "/eft/customers/" + customerId + "/payments?limit=100"
                    + (after == null ? "" : "&after=" + URLEncoder.encode(after, StandardCharsets.UTF_8));
            JsonNode body = JsonMapper.shared().readTree(get(query));
            after = body.path("next").asString();
            if (body.path("items").isEmpty()) {
                return after;
            }
        }
        throw new IllegalStateException("the EFT source did not reach its end");
    }

    /** The {@code lastSeq} the cash-voucher source returns once the customer is read to the end. */
    long cashVoucherEnd(UUID customerId) {
        long since = 0;
        for (int batch = 0; batch < 1000; batch++) {
            JsonNode body = JsonMapper.shared().readTree(
                    get("/cash-vouchers/events?accountRef=" + customerId + "&sinceSeq=" + since + "&max=500"));
            since = body.path("lastSeq").asLong();
            if (body.path("events").isEmpty()) {
                return since;
            }
        }
        throw new IllegalStateException("the cash-voucher source did not reach its end");
    }

    /** The {@code saleId} of the customer's last POS sale, read to the end; null when they have none. */
    String posEnd(UUID customerId) {
        List<String> ids = posSaleIds(customerId);
        return ids.isEmpty() ? null : ids.getLast();
    }

    /** Every POS {@code saleId} of the customer in arrival order, starting each page after the last. */
    List<String> posSaleIds(UUID customerId) {
        List<String> ids = new ArrayList<>();
        for (int page = 0; page < 1000; page++) {
            String query = "/pos/merchants/" + customerId + "/sales?pageLimit=100"
                    + (ids.isEmpty() ? "" : "&startingAfter=" + URLEncoder.encode(ids.getLast(), StandardCharsets.UTF_8));
            JsonNode sales = JsonMapper.shared().readTree(get(query));
            if (sales.isEmpty()) {
                return ids;
            }
            sales.forEach(sale -> ids.add(sale.path("saleId").asString()));
        }
        throw new IllegalStateException("the POS source did not reach its end");
    }

    private String get(String pathAndQuery) {
        return send(HttpRequest.newBuilder(baseUrl().resolve(pathAndQuery))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build());
    }

    private static String send(HttpRequest request) {
        try {
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("the mock answered " + response.statusCode());
            }
            return response.body();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** The demo customers, from the one fixture in {@code contracts}. */
    static List<UUID> demoCustomers() {
        try (InputStream in = MockSources.class.getClassLoader().getResourceAsStream("fixtures/demo-customers.json")) {
            List<UUID> ids = new ArrayList<>();
            for (JsonNode customer : JsonMapper.shared().readTree(in).path("customers")) {
                ids.add(UUID.fromString(customer.path("customerId").asString()));
            }
            return ids;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void close() {
        container.stop();
    }
}
