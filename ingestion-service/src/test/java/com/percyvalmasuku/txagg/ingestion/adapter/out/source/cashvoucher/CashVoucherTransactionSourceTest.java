package com.percyvalmasuku.txagg.ingestion.adapter.out.source.cashvoucher;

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
import java.util.function.LongFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The cash-voucher adapter against a local HTTP server serving canned, failing and slow responses. */
class CashVoucherTransactionSourceTest {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final Duration RESPONSE_TIMEOUT = Duration.ofMillis(500);
    private static final String BODY_MARKER = "body-marker-77231";
    private static final long EPOCH_MS = 1_763_280_930_123L;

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

    /** One event the fake source holds, with the source-wide seq it arrived at. */
    private record Held(long seq, String json) {}

    private HttpServer server;
    private ExecutorService executor;
    private volatile Responder responder;
    private final List<Received> requests = Collections.synchronizedList(new ArrayList<>());
    private CashVoucherTransactionSource source;
    private String baseUrl;

    /** The customer's events in seq order, served as the mock does. */
    private final List<Held> events = Collections.synchronizedList(new ArrayList<>());

    /** The next source-wide seq; steps by 3 so the customer's seqs are not contiguous. */
    private long nextSeq = 1;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        responder = this::serveEvents;
        server.createContext("/cash-vouchers/events", exchange -> {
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
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        source = new CashVoucherTransactionSource(
                new CashVoucherSourceSettings(URI.create(baseUrl), Duration.ofMillis(500), RESPONSE_TIMEOUT));
    }

    @AfterEach
    void stop() {
        source.close();
        server.stop(0);
        executor.shutdownNow();
    }

    private Response serveEvents(Received request) {
        int max = Integer.parseInt(request.query().get("max"));
        long sinceSeq = Long.parseLong(request.query().get("sinceSeq"));
        List<Held> batch;
        synchronized (events) {
            batch = events.stream().filter(held -> held.seq() > sinceSeq).limit(max).toList();
        }
        long lastSeq = batch.isEmpty() ? sinceSeq : batch.getLast().seq();
        return Response.ok("{\"events\":[" + String.join(",", batch.stream().map(Held::json).toList())
                + "],\"lastSeq\":" + lastSeq + "}");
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

    private static String event(String id, long seq) {
        return event(id, seq, "500.00", "\"ISSUED\"", Long.toString(EPOCH_MS), "\"Demo Cash Outlet 12\"");
    }

    private static String event(String id, long seq, String value, String eventType, String occurredAt, String outlet) {
        return "{\"voucherEventId\":\"" + id + "\",\"seq\":" + seq + ",\"value\":" + value
                + ",\"currencyCode\":\"ZAR\",\"eventType\":" + eventType + ",\"occurredAtEpochMs\":" + occurredAt
                + ",\"outlet\":" + outlet + "}";
    }

    /** Appends an event built from its seq; returns that seq. */
    private long add(LongFunction<String> json) {
        long seq = nextSeq;
        nextSeq += 3;
        events.add(new Held(seq, json.apply(seq)));
        return seq;
    }

    private void addEvents(int count) {
        for (int i = 0; i < count; i++) {
            add(seq -> event("CV-" + seq, seq));
        }
    }

    private static List<String> ids(SourcePage page) {
        return page.candidates().stream().map(CanonicalCandidate::sourceTxnId).toList();
    }

    private static Normalisation normalise(CanonicalCandidate candidate) {
        return candidate.normalise(Source.CASH_VOUCHER, CUSTOMER);
    }

    private static CanonicalTransaction accepted(CanonicalCandidate candidate) {
        return ((Normalisation.Accepted) normalise(candidate)).transaction();
    }

    @Test
    void readsTheCashVoucherSource() {
        assertThat(source.source()).isEqualTo(Source.CASH_VOUCHER);
    }

    @Test
    void mapsEachFieldOfAnEventAndReadsEpochMillisAsUtc() {
        long seq = add(s -> event("CV-00000913", s));

        SourcePage page = source.fetchPage(CUSTOMER, Optional.empty());
        CanonicalCandidate candidate = page.candidates().getFirst();

        assertThat(candidate).isEqualTo(new CanonicalCandidate(
                "CV-00000913", "500.00", "ZAR", Direction.DEBIT, Long.toString(EPOCH_MS), null,
                "Cash voucher purchase | Demo Cash Outlet 12", null, null));
        assertThat(page.nextCursor()).contains(Long.toString(seq));
        CanonicalTransaction transaction = accepted(candidate);
        assertThat(transaction.source()).isEqualTo(Source.CASH_VOUCHER);
        assertThat(transaction.amount()).isEqualTo(new BigDecimal("500.0000"));
        assertThat(transaction.currency()).isEqualTo("ZAR");
        assertThat(transaction.direction()).isEqualTo(Direction.DEBIT);
        assertThat(transaction.transactedAt()).isEqualTo(Instant.parse("2025-11-16T08:15:30.123Z"));
        assertThat(transaction.mcc()).isNull();
        assertThat(transaction.maskedCardRef()).isNull();
    }

    @Test
    void valueIsReadExactlyWithoutFloatingPointDrift() {
        add(s -> event("BIG", s, "1234567.89", "\"REDEEMED\"", "0", "\"o\""));
        add(s -> event("TENTH", s, "0.10", "\"ISSUED\"", "0", "\"o\""));
        add(s -> event("INTEGRAL", s, "500", "\"ISSUED\"", "0", "\"o\""));
        add(s -> event("MANY", s, "9007199254740993.01", "\"ISSUED\"", "0", "\"o\""));

        List<CanonicalCandidate> candidates = source.fetchPage(CUSTOMER, Optional.empty()).candidates();

        assertThat(candidates).extracting(CanonicalCandidate::amount)
                .containsExactly("1234567.89", "0.10", "500", "9007199254740993.01");
        assertThat(accepted(candidates.get(0)).amount()).isEqualTo(new BigDecimal("1234567.8900"));
        assertThat(accepted(candidates.get(1)).amount()).isEqualTo(new BigDecimal("0.1000"));
        assertThat(accepted(candidates.get(2)).amount()).isEqualTo(new BigDecimal("500.0000"));
    }

    @Test
    void anAbsurdlyLargeOrFineValueIsRejectedWithoutWritingItOut() {
        add(s -> event("HUGE", s, "1e999999999", "\"ISSUED\"", "0", "\"o\""));
        add(s -> event("TINY", s, "1e-999999999", "\"ISSUED\"", "0", "\"o\""));
        long last = add(s -> event("GOOD", s));

        SourcePage page = source.fetchPage(CUSTOMER, Optional.empty());

        assertThat(page.nextCursor()).contains(Long.toString(last));
        assertThat(page.candidates()).extracting(CanonicalCandidate::amount).containsExactly(null, null, "500.00");
        List<Normalisation> results = page.candidates().stream()
                .map(CashVoucherTransactionSourceTest::normalise).toList();
        assertThat(results.subList(0, 2)).containsExactly(
                new Normalisation.Rejected("HUGE", RejectionReason.UNREADABLE_AMOUNT),
                new Normalisation.Rejected("TINY", RejectionReason.UNREADABLE_AMOUNT));
        assertThat(results.get(2)).isInstanceOf(Normalisation.Accepted.class);
    }

    @Test
    void redeemedIsACreditAndAnyOtherTypeHasNoDirection() {
        add(s -> event("R", s, "1.00", "\"REDEEMED\"", "0", "\"Spaza\""));
        add(s -> event("V", s, "1.00", "\"VOID\"", "0", "\"Spaza\""));
        add(s -> event("L", s, "1.00", "\"issued\"", "0", "\"Spaza\""));
        add(s -> event("N", s, "1.00", "null", "0", "\"Spaza\""));

        SourcePage page = source.fetchPage(CUSTOMER, Optional.empty());

        assertThat(page.candidates()).extracting(CanonicalCandidate::direction)
                .containsExactly(Direction.CREDIT, null, null, null);
        assertThat(page.candidates()).extracting(CanonicalCandidate::description)
                .containsExactly("Cash voucher redemption | Spaza", "Spaza", "Spaza", "Spaza");
        assertThat(normalise(page.candidates().get(1)))
                .isEqualTo(new Normalisation.Rejected("V", RejectionReason.MISSING_DIRECTION));
    }

    @Test
    void descriptionIsTheLabelAloneWhenTheOutletIsMissingOrBlank() {
        add(s -> event("NULL-OUTLET", s, "1.00", "\"ISSUED\"", "0", "null"));
        add(s -> event("BLANK-OUTLET", s, "1.00", "\"REDEEMED\"", "0", "\" \""));
        add(s -> event("NUMERIC-OUTLET", s, "1.00", "\"ISSUED\"", "0", "42"));
        add(s -> event("NEITHER", s, "1.00", "\"VOID\"", "0", "\"\""));

        List<CanonicalCandidate> candidates = source.fetchPage(CUSTOMER, Optional.empty()).candidates();

        assertThat(candidates).extracting(CanonicalCandidate::description)
                .containsExactly("Cash voucher purchase", "Cash voucher redemption", "Cash voucher purchase", null);
    }

    @Test
    void badEventsBecomeRejectedCandidatesAndNeverFailThePage() {
        add(s -> event("GOOD-1", s));
        add(s -> event("STRING-VALUE", s, "\"12.00\"", "\"ISSUED\"", "0", "\"o\""));
        add(s -> event("VOID", s, "12.00", "\"VOID\"", "0", "\"o\""));
        add(s -> event("ZERO", s, "0.00", "\"ISSUED\"", "0", "\"o\""));
        add(s -> event("STRING-TIME", s, "1.00", "\"ISSUED\"", "\"1763280930000\"", "\"o\""));
        add(s -> event("FRACTION-TIME", s, "1.00", "\"ISSUED\"", "1763280930000.5", "\"o\""));
        add(s -> event("NEGATIVE-TIME", s, "1.00", "\"ISSUED\"", "-5", "\"o\""));
        add(s -> event("NO-CURRENCY", s).replace("\"currencyCode\":\"ZAR\",", ""));
        add(s -> "{\"voucherEventId\":42,\"seq\":" + s + ",\"value\":1.00,\"currencyCode\":\"ZAR\","
                + "\"eventType\":\"ISSUED\",\"occurredAtEpochMs\":0,\"outlet\":\"o\"}");
        add(s -> "\"not an object\"");
        long last = add(s -> event("GOOD-2", s));

        SourcePage page = source.fetchPage(CUSTOMER, Optional.empty());

        assertThat(page.candidates()).hasSize(11);
        assertThat(page.nextCursor()).contains(Long.toString(last));
        List<Normalisation> results = page.candidates().stream()
                .map(CashVoucherTransactionSourceTest::normalise).toList();
        assertThat(results.get(0)).isInstanceOf(Normalisation.Accepted.class);
        assertThat(results.get(1)).isEqualTo(new Normalisation.Rejected("STRING-VALUE", RejectionReason.UNREADABLE_AMOUNT));
        assertThat(results.get(2)).isEqualTo(new Normalisation.Rejected("VOID", RejectionReason.MISSING_DIRECTION));
        assertThat(results.get(3)).isEqualTo(new Normalisation.Rejected("ZERO", RejectionReason.NON_POSITIVE_AMOUNT));
        assertThat(results.get(4)).isEqualTo(new Normalisation.Rejected("STRING-TIME", RejectionReason.UNREADABLE_TIMESTAMP));
        assertThat(results.get(5)).isEqualTo(new Normalisation.Rejected("FRACTION-TIME", RejectionReason.UNREADABLE_TIMESTAMP));
        assertThat(results.get(6)).isEqualTo(new Normalisation.Rejected("NEGATIVE-TIME", RejectionReason.UNREADABLE_TIMESTAMP));
        assertThat(results.get(7)).isEqualTo(new Normalisation.Rejected("NO-CURRENCY", RejectionReason.UNKNOWN_CURRENCY));
        assertThat(results.get(8)).isEqualTo(new Normalisation.Rejected(null, RejectionReason.MISSING_TRANSACTION_ID));
        assertThat(results.get(9)).isEqualTo(new Normalisation.Rejected(null, RejectionReason.MISSING_TRANSACTION_ID));
        assertThat(results.get(10)).isInstanceOf(Normalisation.Accepted.class);
    }

    @Test
    void firstFetchSendsSinceSeqZeroAndAsksForTheLargestBatch() {
        source.fetchPage(CUSTOMER, Optional.empty());

        assertThat(requests).singleElement().isEqualTo(new Received(
                "/cash-vouchers/events",
                Map.of("accountRef", CUSTOMER.toString(), "sinceSeq", "0", "max", "500")));
        assertThat(CashVoucherTransactionSource.MAX).isEqualTo(500);
    }

    @Test
    void theCursorIsSentBackAsSinceSeqAndLastSeqBecomesTheCursor() {
        addEvents(3);

        SourcePage first = source.fetchPage(CUSTOMER, Optional.empty());
        assertThat(ids(first)).containsExactly("CV-1", "CV-4", "CV-7");
        assertThat(first.nextCursor()).contains("7");

        assertThat(source.fetchPage(CUSTOMER, first.nextCursor())).as("caught up").isEqualTo(SourcePage.empty());

        addEvents(2);
        SourcePage second = source.fetchPage(CUSTOMER, first.nextCursor());
        assertThat(ids(second)).containsExactly("CV-10", "CV-13");
        assertThat(second.nextCursor()).contains("13");
        assertThat(requests).extracting(request -> request.query().get("sinceSeq"))
                .containsExactly("0", "7", "7");
    }

    @Test
    void moreEventsThanOneBatchAreReadOverSeveralFetches() {
        addEvents(CashVoucherTransactionSource.MAX + 1);

        SourcePage first = source.fetchPage(CUSTOMER, Optional.empty());
        SourcePage second = source.fetchPage(CUSTOMER, first.nextCursor());

        assertThat(first.candidates()).hasSize(CashVoucherTransactionSource.MAX);
        assertThat(second.candidates()).hasSize(1);
        assertThat(second.nextCursor()).contains(Long.toString(nextSeq - 3));
    }

    @Test
    void emptyEventsIsAnEmptyPageWhateverItsLastSeq() {
        responder = request -> Response.ok("{\"events\":[]}");

        assertThat(source.fetchPage(CUSTOMER, Optional.of("12"))).isEqualTo(SourcePage.empty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "x", "", " 1", "1.0", "+1", "9223372036854775808", "99999999999999999999"})
    void aCursorThatIsNotANonNegativeLongFailsTheFetchWithoutARequest(String cursor) {
        Optional<String> stored = Optional.of(cursor);

        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, stored)).isInstanceOf(NonTransientSourceException.class);
        assertThat(requests).isEmpty();
    }

    @Test
    void theLargestCursorIsSent() {
        source.fetchPage(CUSTOMER, Optional.of(Long.toString(Long.MAX_VALUE)));

        assertThat(requests).singleElement()
                .extracting(request -> request.query().get("sinceSeq")).isEqualTo(Long.toString(Long.MAX_VALUE));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"events\":[%s]}",
        "{\"events\":[%s],\"lastSeq\":null}",
        "{\"events\":[%s],\"lastSeq\":\"8\"}",
        "{\"events\":[%s],\"lastSeq\":8.5}",
        "{\"events\":[%s],\"lastSeq\":99999999999999999999}",
        "{\"events\":[%s],\"lastSeq\":5}",
        "{\"events\":[%s],\"lastSeq\":4}",
        "{\"events\":[%s],\"lastSeq\":-1}"
    })
    void eventsWithoutALastSeqPastTheCursorFailTheFetch(String template) {
        responder = request -> Response.ok(template.formatted(event("CV-1", 8)));
        Optional<String> cursor = Optional.of("5");

        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, cursor))
                .isInstanceOf(NonTransientSourceException.class)
                .hasMessageNotContaining("CV-1")
                .hasMessageNotContaining("127.0.0.1")
                .hasMessageNotContaining(baseUrl)
                .hasMessageNotContaining(CUSTOMER.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "not json " + BODY_MARKER, "{\"events\":", "{}", "{\"events\":{}}", "{\"events\":\"" + BODY_MARKER + "\"}",
        "[]", "null", ""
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
        responder = request -> new Response(status, "{\"status\":400,\"detail\":\"" + BODY_MARKER + "\"}", Duration.ZERO);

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

    @Test
    void slowResponseFailsWithinTheResponseTimeoutWithoutTheUrl() {
        addEvents(1);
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
        CashVoucherTransactionSource unreachable = new CashVoucherTransactionSource(new CashVoucherSourceSettings(
                URI.create("http://127.0.0.1:" + port), Duration.ofMillis(500), RESPONSE_TIMEOUT));
        Optional<String> noCursor = Optional.empty();
        try (unreachable) {
            assertThatThrownBy(() -> unreachable.fetchPage(CUSTOMER, noCursor))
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
        assertThatThrownBy(() -> new CashVoucherSourceSettings(withQuery, second, second))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CashVoucherSourceSettings(withoutScheme, second, second))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CashVoucherSourceSettings(valid, Duration.ZERO, second))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CashVoucherSourceSettings(valid, second, negative))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
