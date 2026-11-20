package com.percyvalmasuku.txagg.ingestion.adapter.out.source.eft;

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
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The EFT adapter against a local HTTP server serving canned, failing and slow responses. */
class EftTransactionSourceTest {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final Duration RESPONSE_TIMEOUT = Duration.ofMillis(500);
    private static final String BODY_MARKER = "body-marker-77231";

    /** What the server answers to one request. */
    private record Response(int status, String body, Duration delay) {

        static Response ok(String body) {
            return new Response(200, body, Duration.ZERO);
        }
    }

    /** One request the server received: its path and decoded query. */
    private record Received(String path, Map<String, String> query) {}

    private interface Responder {
        Response answer(Received request);
    }

    private HttpServer server;
    private ExecutorService executor;
    private volatile Responder responder;
    private final List<Received> requests = Collections.synchronizedList(new ArrayList<>());
    private final List<Received> redirected = Collections.synchronizedList(new ArrayList<>());
    private EftTransactionSource source;
    private String baseUrl;

    /** The customer's records in arrival order, served batch by batch as the mock does. */
    private final List<String> records = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        responder = this::serveBatch;
        server.createContext("/eft/customers/", exchange -> {
            Received received = new Received(exchange.getRequestURI().getRawPath(), query(exchange.getRequestURI()));
            requests.add(received);
            Response response = responder.answer(received);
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
        // Where a redirect would lead: a valid batch, which the adapter must never fetch.
        server.createContext("/elsewhere", exchange -> {
            redirected.add(new Received(exchange.getRequestURI().getRawPath(), query(exchange.getRequestURI())));
            byte[] body = ("{\"items\":[" + payment("REDIRECTED") + "],\"next\":\"x\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        source = new EftTransactionSource(
                new EftSourceSettings(URI.create(baseUrl), Duration.ofMillis(500), RESPONSE_TIMEOUT));
    }

    @AfterEach
    void stop() {
        source.close();
        server.stop(0);
        executor.shutdownNow();
    }

    /** Tokens are {@code tok/<n>+} on purpose: characters that must survive the query string. */
    private static String token(int position) {
        return "tok/" + position + "+=";
    }

    private Response serveBatch(Received request) {
        int limit = Integer.parseInt(request.query().get("limit"));
        String after = request.query().get("after");
        int from = after == null ? 0 : Integer.parseInt(after.substring("tok/".length(), after.length() - 2));
        List<String> items;
        synchronized (records) {
            items = List.copyOf(records.subList(Math.min(from, records.size()), Math.min(records.size(), from + limit)));
        }
        return Response.ok("{\"items\":[" + String.join(",", items) + "],\"next\":\""
                + token(from + items.size()) + "\"}");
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

    private static String payment(String id) {
        return payment(id, "\"15250.00\"", "\"DR\"", "\"Salary November\"", "\"Demo Employee Payroll\"");
    }

    private static String payment(String id, String amount, String indicator, String reference, String counterparty) {
        return "{\"paymentId\":\"" + id + "\",\"amount\":" + amount + ",\"currency\":\"ZAR\","
                + "\"debitCreditIndicator\":" + indicator + ",\"valueDateTime\":\"2026-11-16T10:15:30\","
                + "\"reference\":" + reference + ",\"counterpartyName\":" + counterparty + "}";
    }

    private void addRecords(int from, int count) {
        IntStream.range(from, from + count).forEach(i -> records.add(payment("EFT-" + i)));
    }

    private static List<String> ids(SourcePage page) {
        return page.candidates().stream().map(CanonicalCandidate::sourceTxnId).toList();
    }

    private static Normalisation normalise(CanonicalCandidate candidate) {
        return candidate.normalise(Source.EFT, CUSTOMER);
    }

    @Test
    void readsTheEftSource() {
        assertThat(source.source()).isEqualTo(Source.EFT);
    }

    @Test
    void mapsEachFieldOfAnEftPaymentAndConvertsLocalTimeToUtc() {
        records.add(payment("EFT-00000001"));

        CanonicalCandidate candidate = source.fetchPage(CUSTOMER, Optional.empty()).candidates().getFirst();

        assertThat(candidate).isEqualTo(new CanonicalCandidate(
                "EFT-00000001", "15250.00", "ZAR", Direction.DEBIT, "2026-11-16T10:15:30",
                ZoneId.of("Africa/Johannesburg"), "Demo Employee Payroll | Salary November", null, null));
        CanonicalTransaction transaction = ((Normalisation.Accepted) normalise(candidate)).transaction();
        assertThat(transaction.source()).isEqualTo(Source.EFT);
        assertThat(transaction.amount()).isEqualTo(new BigDecimal("15250.0000"));
        assertThat(transaction.currency()).isEqualTo("ZAR");
        assertThat(transaction.direction()).isEqualTo(Direction.DEBIT);
        assertThat(transaction.transactedAt()).as("local minus two hours").isEqualTo(Instant.parse("2026-11-16T08:15:30Z"));
        assertThat(transaction.mcc()).isNull();
        assertThat(transaction.maskedCardRef()).isNull();
    }

    @Test
    void localTimeJustAfterMidnightIsThePreviousUtcDay() {
        records.add(payment("EFT-1").replace("2026-11-16T10:15:30", "2026-01-01T01:30:00"));

        CanonicalTransaction transaction = ((Normalisation.Accepted) normalise(
                source.fetchPage(CUSTOMER, Optional.empty()).candidates().getFirst())).transaction();

        assertThat(transaction.transactedAt()).isEqualTo(Instant.parse("2025-12-31T23:30:00Z"));
    }

    @Test
    void crIsACreditAndAnyOtherIndicatorHasNoDirection() {
        records.add(payment("C", "\"1.00\"", "\"CR\"", "\"r\"", "\"c\""));
        records.add(payment("X", "\"1.00\"", "\"XX\"", "\"r\"", "\"c\""));
        records.add(payment("L", "\"1.00\"", "\"dr\"", "\"r\"", "\"c\""));
        records.add(payment("N", "\"1.00\"", "null", "\"r\"", "\"c\""));

        SourcePage page = source.fetchPage(CUSTOMER, Optional.empty());

        assertThat(page.candidates()).extracting(CanonicalCandidate::direction)
                .containsExactly(Direction.CREDIT, null, null, null);
        assertThat(normalise(page.candidates().get(1)))
                .isEqualTo(new Normalisation.Rejected("X", RejectionReason.MISSING_DIRECTION));
        assertThat(page.nextCursor()).contains(token(4));
    }

    @Test
    void descriptionJoinsCounterpartyAndReferenceOrTakesWhicheverIsPresent() {
        records.add(payment("BOTH", "\"1.00\"", "\"DR\"", "\"Rent\"", "\"Landlord\""));
        records.add(payment("REF-ONLY", "\"1.00\"", "\"DR\"", "\"Rent\"", "null"));
        records.add(payment("PARTY-ONLY", "\"1.00\"", "\"DR\"", "null", "\"Landlord\""));
        records.add(payment("BLANK-PARTY", "\"1.00\"", "\"DR\"", "\"Rent\"", "\" \""));
        records.add(payment("NEITHER", "\"1.00\"", "\"DR\"", "null", "null"));
        records.add(payment("NUMERIC", "\"1.00\"", "\"DR\"", "42", "\"Landlord\""));
        records.add(payment("BLANK-BOTH", "\"1.00\"", "\"DR\"", "\" \"", "\"\""));

        List<CanonicalCandidate> candidates = source.fetchPage(CUSTOMER, Optional.empty()).candidates();

        assertThat(candidates).extracting(CanonicalCandidate::description)
                .containsExactly("Landlord | Rent", "Rent", "Landlord", "Rent", null, "Landlord", null);
        assertThat(normalise(candidates.get(4)))
                .isEqualTo(new Normalisation.Rejected("NEITHER", RejectionReason.MISSING_DESCRIPTION));
        assertThat(normalise(candidates.get(6)))
                .isEqualTo(new Normalisation.Rejected("BLANK-BOTH", RejectionReason.MISSING_DESCRIPTION));
    }

    @Test
    void badRecordsBecomeRejectedCandidatesAndNeverFailThePage() {
        records.add(payment("GOOD-1"));
        records.add(payment("NUMERIC-AMOUNT", "15250.00", "\"DR\"", "\"r\"", "\"c\""));
        records.add(payment("ZERO", "\"0.00\"", "\"DR\"", "\"r\"", "\"c\""));
        records.add(payment("BAD-TIME").replace("2026-11-16T10:15:30", "16/11/2026 10:15"));
        records.add(payment("NO-CURRENCY").replace("\"currency\":\"ZAR\",", ""));
        records.add("{\"paymentId\":42,\"amount\":\"1.00\",\"currency\":\"ZAR\",\"debitCreditIndicator\":\"DR\","
                + "\"valueDateTime\":\"2026-11-16T10:15:30\",\"reference\":\"r\",\"counterpartyName\":\"c\"}");
        records.add("\"not an object\"");
        records.add(payment("GOOD-2"));

        SourcePage page = source.fetchPage(CUSTOMER, Optional.empty());

        assertThat(page.candidates()).hasSize(8);
        assertThat(page.nextCursor()).contains(token(8));
        List<Normalisation> results = page.candidates().stream().map(EftTransactionSourceTest::normalise).toList();
        assertThat(results.get(0)).isInstanceOf(Normalisation.Accepted.class);
        assertThat(results.get(1)).isEqualTo(new Normalisation.Rejected("NUMERIC-AMOUNT", RejectionReason.UNREADABLE_AMOUNT));
        assertThat(results.get(2)).isEqualTo(new Normalisation.Rejected("ZERO", RejectionReason.NON_POSITIVE_AMOUNT));
        assertThat(results.get(3)).isEqualTo(new Normalisation.Rejected("BAD-TIME", RejectionReason.UNREADABLE_TIMESTAMP));
        assertThat(results.get(4)).isEqualTo(new Normalisation.Rejected("NO-CURRENCY", RejectionReason.UNKNOWN_CURRENCY));
        assertThat(results.get(5)).isEqualTo(new Normalisation.Rejected(null, RejectionReason.MISSING_TRANSACTION_ID));
        assertThat(results.get(6)).isEqualTo(new Normalisation.Rejected(null, RejectionReason.MISSING_TRANSACTION_ID));
        assertThat(results.get(7)).isInstanceOf(Normalisation.Accepted.class);
    }

    @Test
    void firstFetchSendsNoTokenAndAsksForTheLargestBatch() {
        source.fetchPage(CUSTOMER, Optional.empty());

        assertThat(requests).singleElement().isEqualTo(new Received(
                "/eft/customers/" + CUSTOMER + "/payments", Map.of("limit", "100")));
        assertThat(EftTransactionSource.LIMIT).isEqualTo(100);
    }

    @Test
    void theCursorIsSentBackVerbatimAsAfterAndNextBecomesTheCursor() {
        addRecords(0, 3);

        SourcePage first = source.fetchPage(CUSTOMER, Optional.empty());
        assertThat(ids(first)).containsExactly("EFT-0", "EFT-1", "EFT-2");
        assertThat(first.nextCursor()).contains(token(3));

        assertThat(source.fetchPage(CUSTOMER, first.nextCursor())).as("caught up").isEqualTo(SourcePage.empty());

        addRecords(3, 2);
        SourcePage second = source.fetchPage(CUSTOMER, first.nextCursor());
        assertThat(ids(second)).containsExactly("EFT-3", "EFT-4");
        assertThat(second.nextCursor()).contains(token(5));
        assertThat(requests).extracting(request -> request.query().get("after"))
                .containsExactly(null, token(3), token(3));
    }

    @Test
    void moreRecordsThanOneBatchAreReadOverSeveralFetches() {
        addRecords(0, EftTransactionSource.LIMIT + 1);

        SourcePage first = source.fetchPage(CUSTOMER, Optional.empty());
        SourcePage second = source.fetchPage(CUSTOMER, first.nextCursor());

        assertThat(first.candidates()).hasSize(EftTransactionSource.LIMIT);
        assertThat(ids(second)).containsExactly("EFT-" + EftTransactionSource.LIMIT);
        assertThat(second.nextCursor()).contains(token(EftTransactionSource.LIMIT + 1));
    }

    @Test
    void emptyBatchIsAnEmptyPageWhateverItsNext() {
        responder = request -> Response.ok("{\"items\":[]}");

        assertThat(source.fetchPage(CUSTOMER, Optional.of("t"))).isEqualTo(SourcePage.empty());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"items\":[%s]}",
        "{\"items\":[%s],\"next\":null}",
        "{\"items\":[%s],\"next\":\"\"}",
        "{\"items\":[%s],\"next\":7}"
    })
    void itemsWithoutANextTokenFailTheFetch(String template) {
        responder = request -> Response.ok(template.formatted(payment("EFT-1")));

        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, Optional.empty()))
                .isInstanceOf(NonTransientSourceException.class)
                .hasMessageNotContaining("EFT-1");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "not json " + BODY_MARKER, "{\"items\":", "{}", "{\"items\":{}}", "{\"items\":\"" + BODY_MARKER + "\"}", "[]", "null", ""
    })
    void unreadableBodyFailsTheFetchWithoutQuotingIt(String body) {
        responder = request -> Response.ok(body);

        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, Optional.empty()))
                .isInstanceOf(NonTransientSourceException.class)
                .hasMessageNotContaining(BODY_MARKER)
                .hasMessageNotContaining("not json")
                .hasMessageNotContaining("127.0.0.1");
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 503, 404, 400, 302})
    void nonSuccessStatusFailsTheFetchWithoutTheUrlOrBody(int status) {
        responder = request -> new Response(status, "{\"errorCode\":\"" + BODY_MARKER + "\"}", Duration.ZERO);

        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, Optional.empty()))
                .isInstanceOf(status >= 500 ? IllegalStateException.class : NonTransientSourceException.class)
                .hasMessageNotContaining(BODY_MARKER)
                .hasMessageNotContaining("127.0.0.1")
                .hasMessageNotContaining(CUSTOMER.toString());
        if (status >= 500) {
            assertThat(catchThrowable(() -> source.fetchPage(CUSTOMER, Optional.empty())))
                    .as("a 5xx is transient").isNotInstanceOf(NonTransientSourceException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {302, 307})
    void redirectIsNotFollowedAndFailsTheFetch(int status) {
        String location = baseUrl + "/elsewhere";
        server.removeContext("/eft/customers/");
        server.createContext("/eft/customers/", exchange -> {
            requests.add(new Received(exchange.getRequestURI().getRawPath(), query(exchange.getRequestURI())));
            exchange.getResponseHeaders().add("Location", location);
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });

        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, Optional.empty())).isInstanceOf(NonTransientSourceException.class);
        assertThat(requests).hasSize(1);
        assertThat(redirected).as("the redirect target received no request").isEmpty();
    }

    @Test
    void slowResponseFailsWithinTheResponseTimeoutWithoutTheUrl() {
        records.add(payment("EFT-1"));
        Responder serve = responder;
        responder = request -> new Response(200, serve.answer(request).body(), Duration.ofSeconds(5));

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
        EftTransactionSource unreachable = new EftTransactionSource(new EftSourceSettings(
                URI.create("http://127.0.0.1:" + port), Duration.ofMillis(500), RESPONSE_TIMEOUT));
        try (unreachable) {
            assertThatThrownBy(() -> unreachable.fetchPage(CUSTOMER, Optional.empty()))
                    .isInstanceOf(IllegalStateException.class)
                    .isNotInstanceOf(NonTransientSourceException.class)
                    .hasMessageNotContaining("127.0.0.1");
        }
    }

    @Test
    void settingsRefuseAQueryOrANonPositiveTimeout() {
        URI withQuery = URI.create("http://h?x=1");
        URI withoutScheme = URI.create("mock-sources:8080");
        URI valid = URI.create("http://h");
        Duration second = Duration.ofSeconds(1);
        Duration negative = Duration.ofSeconds(-1);
        assertThatThrownBy(() -> new EftSourceSettings(withQuery, second, second))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EftSourceSettings(withoutScheme, second, second))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EftSourceSettings(valid, Duration.ZERO, second))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EftSourceSettings(valid, second, negative))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
