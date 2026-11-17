package com.percyvalmasuku.txagg.mocks;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Plain HTTP calls to the mock on its random port, as a source client would make them. */
public final class TestHttp {

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private final int port;

    public TestHttp(int port) {
        this.port = port;
    }

    public HttpResponse<String> get(String pathAndQuery) {
        return send(HttpRequest.newBuilder(uri(pathAndQuery)).GET().build());
    }

    public HttpResponse<String> postJson(String path, String json) {
        return send(HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build());
    }

    /** Every card record of the customer, following page-number pagination to the end. */
    public List<JsonNode> allCardRecords(UUID customerId, int size) {
        List<JsonNode> records = new ArrayList<>();
        for (int page = 0; ; page++) {
            JsonNode body = json(get("/card/transactions?customerId=" + customerId + "&page=" + page + "&size=" + size));
            if (body.path("content").isEmpty()) {
                return records;
            }
            body.path("content").forEach(records::add);
        }
    }

    public long cardTotal(UUID customerId) {
        return json(get("/card/transactions?customerId=" + customerId)).path("totalElements").asLong();
    }

    /** Every EFT record of the customer, following continuation tokens to the end. */
    public List<JsonNode> allEftRecords(UUID customerId, int limit) {
        return readEftToTheEnd(customerId, null, limit).records();
    }

    /** EFT records read to the end from a token, and the token that marks the end. */
    public record EftRead(List<JsonNode> records, String next) {}

    /** Follows {@code next} from {@code after} (null for the first batch) until a batch is empty. */
    public EftRead readEftToTheEnd(UUID customerId, String after, int limit) {
        List<JsonNode> records = new ArrayList<>();
        String token = after;
        while (true) {
            JsonNode body = json(get(eftPath(customerId, token, limit)));
            if (body.path("items").isEmpty()) {
                return new EftRead(records, body.path("next").asString());
            }
            body.path("items").forEach(records::add);
            token = body.path("next").asString();
        }
    }

    public long eftTotal(UUID customerId) {
        return allEftRecords(customerId, 100).size();
    }

    public static String eftPath(UUID customerId, String after, int limit) {
        return "/eft/customers/" + customerId + "/payments?limit=" + limit + (after == null ? "" : "&after=" + URLEncoder.encode(after, StandardCharsets.UTF_8));
    }

    public static JsonNode json(HttpResponse<String> response) {
        return JsonMapper.shared().readTree(response.body());
    }

    private URI uri(String pathAndQuery) {
        return URI.create("http://localhost:" + port + pathAndQuery);
    }

    private static HttpResponse<String> send(HttpRequest request) {
        try {
            return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
