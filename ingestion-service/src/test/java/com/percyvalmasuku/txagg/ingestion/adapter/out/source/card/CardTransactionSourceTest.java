package com.percyvalmasuku.txagg.ingestion.adapter.out.source.card;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.percyvalmasuku.txagg.ingestion.adapter.out.source.NonTransientSourceException;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.SourceTimeoutException;
import com.percyvalmasuku.txagg.ingestion.application.SourcePage;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalCandidate;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalTransaction;
import com.percyvalmasuku.txagg.ingestion.domain.Direction;
import com.percyvalmasuku.txagg.ingestion.domain.Normalisation;
import com.percyvalmasuku.txagg.ingestion.domain.RejectionReason;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The card adapter against a local HTTP server serving canned, failing and slow responses. */
class CardTransactionSourceTest {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final Duration RESPONSE_TIMEOUT = Duration.ofMillis(500);

    /** What the server answers to one request. */
    private record Response(int status, String body, Duration delay) {

        static Response ok(String body) {
            return new Response(200, body, Duration.ZERO);
        }
    }

    private interface Responder {
        Response answer(Map<String, String> query);
    }

    private HttpServer server;
    private ExecutorService executor;
    private volatile Responder responder;
    private final List<Map<String, String>> requests = Collections.synchronizedList(new ArrayList<>());
    private final List<Map<String, String>> redirected = Collections.synchronizedList(new ArrayList<>());
    private CardTransactionSource source;

    /** The customer's records in arrival order, served page by page as the mock does. */
    private final List<String> records = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        responder = this::servePage;
        server.createContext("/card/transactions", exchange -> {
            Map<String, String> query = query(exchange.getRequestURI());
            requests.add(query);
            Response response = responder.answer(query);
            try {
                // A slow source is the behaviour under test: the server really waits.
                Thread.sleep(response.delay()); // NOSONAR java:S2925
                byte[] body = response.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(response.status(), body.length == 0 ? -1 : body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            } catch (InterruptedException | IOException _) {
                // The client gave up; nothing to answer.
            } finally {
                exchange.close();
            }
        });
        // Where a redirect would lead: a valid page, which the adapter must never fetch.
        server.createContext("/elsewhere", exchange -> {
            redirected.add(query(exchange.getRequestURI()));
            byte[] body = ("{\"content\":[" + cardRecord("REDIRECTED") + "]}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
            exchange.close();
        });
        server.start();
        source = new CardTransactionSource(new CardSourceSettings(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                Duration.ofMillis(500),
                RESPONSE_TIMEOUT));
    }

    @AfterEach
    void stop() {
        source.close();
        server.stop(0);
        executor.shutdownNow();
    }

    private Response servePage(Map<String, String> query) {
        int page = Integer.parseInt(query.get("page"));
        int size = Integer.parseInt(query.get("size"));
        List<String> content;
        synchronized (records) {
            int from = Math.min(records.size(), page * size);
            content = List.copyOf(records.subList(from, Math.min(records.size(), from + size)));
        }
        return Response.ok("{\"content\":[" + String.join(",", content) + "],\"page\":" + page
                + ",\"size\":" + size + ",\"totalElements\":" + records.size() + ",\"totalPages\":0}");
    }

    private static Map<String, String> query(URI uri) {
        Map<String, String> query = new LinkedHashMap<>();
        if (uri.getRawQuery() != null) {
            for (String pair : uri.getRawQuery().split("&")) {
                String[] parts = pair.split("=", 2);
                query.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                        parts.length > 1 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "");
            }
        }
        return query;
    }

    private static String cardRecord(String id) {
        return cardRecord(id, "45999", "\"ZAR\"", "\"PURCHASE\"");
    }

    private static String cardRecord(String id, String amountMinor, String currency, String type) {
        return "{\"transactionId\":\"" + id + "\",\"amountMinor\":" + amountMinor + ",\"currency\":" + currency
                + ",\"type\":" + type + ",\"transactedAt\":\"2026-11-16T08:15:30Z\","
                + "\"merchantName\":\"Paws Vet Clinic\",\"mcc\":\"0742\",\"maskedCard\":\"XXXX-XXXX-XXXX-4821\"}";
    }

    private void addRecords(int from, int count) {
        IntStream.range(from, from + count).forEach(i -> records.add(cardRecord("CRD-" + i)));
    }

    private static List<String> ids(SourcePage page) {
        return page.candidates().stream().map(CanonicalCandidate::sourceTxnId).toList();
    }

    private static Normalisation normalise(CanonicalCandidate candidate) {
        return candidate.normalise(Source.CARD, CUSTOMER);
    }

    @Test
    void readsTheCardSource() {
        assertThat(source.source()).isEqualTo(Source.CARD);
    }

    @Test
    void mapsEachFieldOfACardRecord() {
        records.add(cardRecord("CRD-00000001"));

        CanonicalCandidate candidate = source.fetchPage(CUSTOMER, Optional.empty()).candidates().getFirst();

        assertThat(candidate).isEqualTo(new CanonicalCandidate(
                "CRD-00000001", "459.99", "ZAR", Direction.DEBIT, "2026-11-16T08:15:30Z", null,
                "Paws Vet Clinic", "0742", "****4821"));
        CanonicalTransaction transaction =
                ((Normalisation.Accepted) normalise(candidate)).transaction();
        assertThat(transaction.amount()).isEqualTo(new BigDecimal("459.9900"));
        assertThat(transaction.mcc()).isEqualTo("0742");
        assertThat(transaction.maskedCardRef()).isEqualTo("****4821");
        assertThat(transaction.transactedAt()).isEqualTo(Instant.parse("2026-11-16T08:15:30Z"));
        assertThat(transaction.direction()).isEqualTo(Direction.DEBIT);
    }

    @Test
    void refundIsACreditAndAnyOtherTypeHasNoDirection() {
        records.add(cardRecord("R", "100", "\"ZAR\"", "\"REFUND\""));
        records.add(cardRecord("O", "100", "\"ZAR\"", "\"CHARGEBACK\""));

        List<CanonicalCandidate> candidates = source.fetchPage(CUSTOMER, Optional.empty()).candidates();

        assertThat(candidates).extracting(CanonicalCandidate::direction).containsExactly(Direction.CREDIT, null);
        assertThat(normalise(candidates.get(1)))
                .isEqualTo(new Normalisation.Rejected("O", RejectionReason.MISSING_DIRECTION));
    }

    @Test
    void minorUnitsFollowTheCurrencysFractionDigits() {
        records.add(cardRecord("ZAR", "5", "\"ZAR\"", "\"PURCHASE\""));
        records.add(cardRecord("JPY", "1500", "\"JPY\"", "\"PURCHASE\""));
        records.add(cardRecord("BHD", "12345", "\"BHD\"", "\"PURCHASE\""));
        records.add(cardRecord("UNKNOWN", "12345", "\"QQQ\"", "\"PURCHASE\""));

        List<CanonicalCandidate> candidates = source.fetchPage(CUSTOMER, Optional.empty()).candidates();

        assertThat(candidates).extracting(CanonicalCandidate::amount).containsExactly("0.05", "1500", "12.345", "12345");
        assertThat(normalise(candidates.get(3)))
                .as("refused for its currency, not its amount")
                .isEqualTo(new Normalisation.Rejected("UNKNOWN", RejectionReason.UNKNOWN_CURRENCY));
    }

    @Test
    void badRecordsBecomeRejectedCandidatesAndNeverFailThePage() {
        records.add(cardRecord("GOOD-1"));
        records.add(cardRecord("TEXT-AMOUNT", "\"x\"", "\"ZAR\"", "\"PURCHASE\""));
        records.add(cardRecord("DECIMAL-AMOUNT", "459.99", "\"ZAR\"", "\"PURCHASE\""));
        records.add("{\"transactionId\":\"NO-TYPE\",\"amountMinor\":100,\"currency\":\"ZAR\","
                + "\"transactedAt\":\"2026-11-16T08:15:30Z\",\"merchantName\":\"Shop\",\"mcc\":\"5411\","
                + "\"maskedCard\":\"XXXX-XXXX-XXXX-1234\"}");
        records.add("{\"transactionId\":42,\"amountMinor\":100,\"currency\":\"ZAR\",\"type\":\"PURCHASE\","
                + "\"transactedAt\":\"2026-11-16T08:15:30Z\",\"merchantName\":\"Shop\"}");
        records.add(cardRecord("NUMERIC-MCC").replace("\"mcc\":\"0742\"", "\"mcc\":742"));
        records.add(cardRecord("FULL-CARD").replace("XXXX-XXXX-XXXX-4821", "4111111111111111"));
        records.add("\"not an object\"");
        records.add(cardRecord("GOOD-2"));

        SourcePage page = source.fetchPage(CUSTOMER, Optional.empty());

        assertThat(page.candidates()).hasSize(9);
        assertThat(page.nextCursor()).contains("0:9");
        List<Normalisation> results = page.candidates().stream().map(CardTransactionSourceTest::normalise).toList();
        assertThat(results.get(0)).isInstanceOf(Normalisation.Accepted.class);
        assertThat(results.get(1)).isEqualTo(new Normalisation.Rejected("TEXT-AMOUNT", RejectionReason.UNREADABLE_AMOUNT));
        assertThat(results.get(2)).isEqualTo(new Normalisation.Rejected("DECIMAL-AMOUNT", RejectionReason.UNREADABLE_AMOUNT));
        assertThat(results.get(3)).isEqualTo(new Normalisation.Rejected("NO-TYPE", RejectionReason.MISSING_DIRECTION));
        assertThat(results.get(4)).isEqualTo(new Normalisation.Rejected(null, RejectionReason.MISSING_TRANSACTION_ID));
        assertThat(results.get(5)).isEqualTo(new Normalisation.Rejected("NUMERIC-MCC", RejectionReason.MALFORMED_MCC));
        assertThat(results.get(6))
                .isEqualTo(new Normalisation.Rejected("FULL-CARD", RejectionReason.MALFORMED_MASKED_CARD_REF));
        assertThat(results.get(7)).isEqualTo(new Normalisation.Rejected(null, RejectionReason.MISSING_TRANSACTION_ID));
        assertThat(results.get(8)).isInstanceOf(Normalisation.Accepted.class);
        assertThat(page.candidates().get(6).toString()).doesNotContain("4111");
    }

    @Test
    void requestsTheCustomersPageWithTheFixedPageSize() {
        source.fetchPage(CUSTOMER, Optional.of("3:0"));

        assertThat(requests).singleElement().isEqualTo(Map.of(
                "customerId", CUSTOMER.toString(), "page", "3", "size", Integer.toString(CardTransactionSource.PAGE_SIZE)));
        assertThat(CardTransactionSource.PAGE_SIZE).isEqualTo(100);
    }

    @Test
    void partialPageMovesTheCursorWithinThePageAndOnlyNewRecordsFollow() {
        addRecords(0, 3);

        SourcePage first = source.fetchPage(CUSTOMER, Optional.empty());
        assertThat(ids(first)).containsExactly("CRD-0", "CRD-1", "CRD-2");
        assertThat(first.nextCursor()).contains("0:3");

        assertThat(source.fetchPage(CUSTOMER, first.nextCursor()).isEmpty()).as("caught up").isTrue();

        addRecords(3, 2);
        SourcePage second = source.fetchPage(CUSTOMER, first.nextCursor());
        assertThat(ids(second)).containsExactly("CRD-3", "CRD-4");
        assertThat(second.nextCursor()).contains("0:5");
    }

    @Test
    void fullPageMovesTheCursorToTheNextPage() {
        addRecords(0, CardTransactionSource.PAGE_SIZE + 1);

        SourcePage first = source.fetchPage(CUSTOMER, Optional.of("0:40"));
        assertThat(first.candidates()).hasSize(CardTransactionSource.PAGE_SIZE - 40);
        assertThat(ids(first).getFirst()).isEqualTo("CRD-40");
        assertThat(first.nextCursor()).contains("1:0");

        SourcePage second = source.fetchPage(CUSTOMER, first.nextCursor());
        assertThat(ids(second)).containsExactly("CRD-" + CardTransactionSource.PAGE_SIZE);
        assertThat(second.nextCursor()).contains("1:1");
        assertThat(requests).extracting(query -> query.get("page")).containsExactly("0", "1");
    }

    @Test
    void recordsExactlyFillingAPageLeadToAnEmptyFollowingPage() {
        addRecords(0, CardTransactionSource.PAGE_SIZE);

        SourcePage first = source.fetchPage(CUSTOMER, Optional.empty());
        assertThat(first.nextCursor()).contains("1:0");

        assertThat(source.fetchPage(CUSTOMER, first.nextCursor()).isEmpty()).isTrue();
        assertThat(requests).extracting(query -> query.get("page")).containsExactly("0", "1");
    }

    @Test
    void pastTheEndIsAnEmptyPage() {
        assertThat(source.fetchPage(CUSTOMER, Optional.empty())).isEqualTo(SourcePage.empty());
        assertThat(source.fetchPage(CUSTOMER, Optional.of("7:0"))).isEqualTo(SourcePage.empty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "0", "abc", "1:", ":1", "-1:0", "0:-1", "0:100", "1:2:3", "9999999999:0", " 0:1"})
    void unreadableCursorFailsTheFetchWithoutARequest(String cursor) {
        Optional<String> unreadable = Optional.of(cursor);
        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, unreadable))
                .isInstanceOf(NonTransientSourceException.class);
        assertThat(requests).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 503, 404, 400, 302})
    void nonSuccessStatusFailsTheFetch(int status) {
        responder = query -> new Response(status, "{\"content\":[]}", Duration.ZERO);

        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, Optional.empty()))
                .isInstanceOf(status >= 500 ? IllegalStateException.class : NonTransientSourceException.class);
        if (status >= 500) {
            assertThat(catchThrowable(() -> source.fetchPage(CUSTOMER, Optional.empty())))
                    .as("a 5xx is transient").isNotInstanceOf(NonTransientSourceException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {302, 307})
    void redirectIsNotFollowedAndFailsTheFetch(int status) {
        String location = "http://127.0.0.1:" + server.getAddress().getPort() + "/elsewhere?page=0";
        server.removeContext("/card/transactions");
        server.createContext("/card/transactions", exchange -> {
            requests.add(query(exchange.getRequestURI()));
            exchange.getResponseHeaders().add("Location", location);
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });

        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, Optional.empty()))
                .isInstanceOf(NonTransientSourceException.class);
        assertThat(requests).hasSize(1);
        assertThat(redirected).as("the redirect target received no request").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"not json", "{\"content\":", "", "{}", "{\"content\":{}}", "[]", "null"})
    void unreadableBodyFailsTheFetch(String body) {
        responder = query -> Response.ok(body);

        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, Optional.empty()))
                .isInstanceOf(NonTransientSourceException.class);
    }

    @Test
    void moreRecordsThanThePageSizeFailTheFetch() {
        String content = IntStream.range(0, CardTransactionSource.PAGE_SIZE + 1)
                .mapToObj(i -> cardRecord("CRD-" + i))
                .collect(Collectors.joining(","));
        responder = query -> Response.ok("{\"content\":[" + content + "]}");

        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, Optional.empty()))
                .isInstanceOf(NonTransientSourceException.class);
    }

    @Test
    void slowResponseFailsWithinTheResponseTimeout() {
        records.add(cardRecord("CRD-1"));
        Responder serve = responder;
        responder = query -> new Response(200, serve.answer(query).body(), Duration.ofSeconds(5));

        long started = System.nanoTime();
        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, Optional.empty()))
                .isInstanceOf(SourceTimeoutException.class)
                .isNotInstanceOf(NonTransientSourceException.class)
                .hasMessageNotContaining("127.0.0.1")
                .hasMessageNotContaining(CUSTOMER.toString());
        Duration took = Duration.ofNanos(System.nanoTime() - started);

        assertThat(took).isLessThan(RESPONSE_TIMEOUT.plusSeconds(1));
    }

    @Test
    void refusedConnectionFailsTheFetch() {
        int port = server.getAddress().getPort();
        server.stop(0);
        CardTransactionSource unreachable = new CardTransactionSource(new CardSourceSettings(
                URI.create("http://127.0.0.1:" + port), Duration.ofMillis(500), RESPONSE_TIMEOUT));
        try (unreachable) {
            assertThatThrownBy(() -> unreachable.fetchPage(CUSTOMER, Optional.empty()))
                    .isInstanceOf(RuntimeException.class)
                    .isNotInstanceOf(NonTransientSourceException.class)
                    .hasMessageNotContaining("127.0.0.1")
                    .hasMessageNotContaining(CUSTOMER.toString());
        }
    }

    @Test
    void settingsRefuseAQueryOrANonPositiveTimeout() {
        URI withQuery = URI.create("http://h?x=1");
        URI withoutScheme = URI.create("mock-sources:8080");
        URI valid = URI.create("http://h");
        Duration second = Duration.ofSeconds(1);
        Duration negative = Duration.ofSeconds(-1);
        assertThatThrownBy(() -> new CardSourceSettings(withQuery, second, second))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CardSourceSettings(withoutScheme, second, second))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CardSourceSettings(valid, Duration.ZERO, second))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CardSourceSettings(valid, second, negative))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
