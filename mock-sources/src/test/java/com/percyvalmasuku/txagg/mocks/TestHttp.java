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
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Plain HTTP calls to the mock on its random port, as a source client would make them. */
public final class TestHttp {

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Pattern NEXT_LINK = Pattern.compile("^<([^>]+)>; rel=\"next\"$");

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

    public HttpResponse<String> putJson(String path, String json) {
        return send(HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(json))
                .build());
    }

    /** A PUT whose body is sent as plain text, not JSON. */
    public HttpResponse<String> putText(String path, String body) {
        return send(HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "text/plain")
                .PUT(HttpRequest.BodyPublishers.ofString(body))
                .build());
    }

    public HttpResponse<String> delete(String path) {
        return send(HttpRequest.newBuilder(uri(path)).DELETE().build());
    }

    /** A GET that runs in the background, for a request a fault holds. */
    public CompletableFuture<HttpResponse<String>> getAsync(String pathAndQuery) {
        return HTTP.sendAsync(HttpRequest.newBuilder(uri(pathAndQuery)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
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
            HttpResponse<String> response = get(eftPath(customerId, token, limit));
            if (response.statusCode() != 200) {
                throw new IllegalStateException("the EFT source answered " + response.statusCode());
            }
            JsonNode body = json(response);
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

    /** Every cash-voucher event of the customer, following {@code lastSeq} to the end. */
    public List<JsonNode> allVoucherRecords(UUID customerId, int max) {
        return readVouchersToTheEnd(customerId, 0, max).records();
    }

    /** Cash-voucher events read to the end from a sequence number, and the {@code lastSeq} at the end. */
    public record VoucherRead(List<JsonNode> records, long lastSeq) {}

    /** Follows {@code lastSeq} from {@code sinceSeq} until a response holds no event. */
    public VoucherRead readVouchersToTheEnd(UUID customerId, long sinceSeq, int max) {
        List<JsonNode> records = new ArrayList<>();
        long since = sinceSeq;
        while (true) {
            HttpResponse<String> response = get(voucherPath(customerId, since, max));
            if (response.statusCode() != 200) {
                throw new IllegalStateException("the cash-voucher source answered " + response.statusCode());
            }
            JsonNode body = json(response);
            if (body.path("events").isEmpty()) {
                return new VoucherRead(records, body.path("lastSeq").asLong());
            }
            body.path("events").forEach(records::add);
            since = body.path("lastSeq").asLong();
        }
    }

    public long voucherTotal(UUID customerId) {
        return allVoucherRecords(customerId, 500).size();
    }

    public static String voucherPath(UUID customerId, long sinceSeq, int max) {
        return "/cash-vouchers/events?accountRef=" + customerId + "&sinceSeq=" + sinceSeq + "&max=" + max;
    }

    /** POS sales read to the end from a sale, and the last {@code saleId} read (or the one started after). */
    public record PosRead(List<JsonNode> records, String lastSaleId) {}

    /** Every POS sale of the customer, following {@code Link rel="next"} to the end. */
    public List<JsonNode> allPosRecords(UUID customerId, int pageLimit) {
        return readPosToTheEnd(customerId, null, pageLimit).records();
    }

    /**
     * Requests the page after {@code startingAfter} (null for the first) and follows each
     * {@code Link rel="next"} until a response has none.
     */
    public PosRead readPosToTheEnd(UUID customerId, String startingAfter, int pageLimit) {
        List<JsonNode> records = new ArrayList<>();
        String last = startingAfter;
        String next = posPath(customerId, startingAfter, pageLimit);
        while (next != null) {
            HttpResponse<String> response = get(next);
            if (response.statusCode() != 200) {
                throw new IllegalStateException("the POS source answered " + response.statusCode());
            }
            for (JsonNode sale : json(response)) {
                records.add(sale);
                last = sale.path("saleId").asString();
            }
            next = nextLink(response);
        }
        return new PosRead(records, last);
    }

    public long posTotal(UUID customerId) {
        return allPosRecords(customerId, 100).size();
    }

    public static String posPath(UUID customerId, String startingAfter, int pageLimit) {
        return "/pos/merchants/" + customerId + "/sales?pageLimit=" + pageLimit
                + (startingAfter == null ? "" : "&startingAfter=" + URLEncoder.encode(startingAfter, StandardCharsets.UTF_8));
    }

    /** The URL of the response's {@code Link rel="next"}, or null when it has none. */
    public static String nextLink(HttpResponse<String> response) {
        return response.headers().firstValue("Link")
                .map(NEXT_LINK::matcher)
                .filter(Matcher::matches)
                .map(matcher -> matcher.group(1))
                .orElse(null);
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
