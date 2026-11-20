package com.percyvalmasuku.txagg.ingestion.adapter.out.source.pos;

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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The POS adapter against a local HTTP server serving canned, failing and slow responses. */
class PosTransactionSourceTest {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final Duration RESPONSE_TIMEOUT = Duration.ofMillis(500);
    private static final String BODY_MARKER = "body-marker-77231";
    private static final String SALES_PATH = "/pos/merchants/" + CUSTOMER + "/sales";

    /** What the server answers to one request. */
    private record Response(int status, String body, String link, Duration delay) {

        static Response ok(String body) {
            return new Response(200, body, null, Duration.ZERO);
        }
    }

    /** One request the server received: its raw path and decoded query. */
    private record Received(String path, Map<String, String> query) {}

    private interface Responder {
        Response answer(Received request);
    }

    /** One sale the fake source holds. */
    private record Held(String saleId, String json) {}

    private HttpServer server;
    private ExecutorService executor;
    private volatile Responder responder;
    private final List<Received> requests = Collections.synchronizedList(new ArrayList<>());
    private PosTransactionSource source;
    private String baseUrl;

    /** The customer's sales in arrival order, served as the mock does. */
    private final List<Held> sales = Collections.synchronizedList(new ArrayList<>());

    /** The next source-wide number; steps by 3 so the customer's ids are not contiguous. */
    private long nextSeq = 1;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        responder = this::serveSales;
        server.createContext("/pos/merchants/", exchange -> {
            Received received = new Received(exchange.getRequestURI().getRawPath(), query(exchange.getRequestURI()));
            requests.add(received);
            Response response = responder.answer(received);
            try {
                // A slow source is the behaviour under test: the server really waits.
                Thread.sleep(response.delay()); // NOSONAR java:S2925
                byte[] body = response.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                if (response.link() != null) {
                    exchange.getResponseHeaders().add("Link", response.link());
                }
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
        source = new PosTransactionSource(
                new PosSourceSettings(URI.create(baseUrl), Duration.ofMillis(500), RESPONSE_TIMEOUT));
    }

    @AfterEach
    void stop() {
        source.close();
        server.stop(0);
        executor.shutdownNow();
    }

    /** As the mock: after {@code startingAfter}, at most {@code pageLimit}; 400 for an unknown sale. */
    private Response serveSales(Received request) {
        int pageLimit = Integer.parseInt(request.query().getOrDefault("pageLimit", "20"));
        String startingAfter = request.query().get("startingAfter");
        List<Held> held;
        synchronized (sales) {
            held = List.copyOf(sales);
        }
        int from = 0;
        if (startingAfter != null) {
            int index = held.stream().map(Held::saleId).toList().indexOf(startingAfter);
            if (index < 0) {
                return new Response(400,
                        "{\"error\":\"invalid_request\",\"message\":\"startingAfter is not a sale of this merchant\"}",
                        null, Duration.ZERO);
            }
            from = index + 1;
        }
        int to = Math.min(from + pageLimit, held.size());
        List<Held> page = held.subList(from, to);
        String link = to < held.size()
                ? "<" + SALES_PATH + "?startingAfter=" + page.getLast().saleId() + "&pageLimit=" + pageLimit + ">; rel=\"next\""
                : null;
        return new Response(200, "[" + String.join(",", page.stream().map(Held::json).toList()) + "]", link, Duration.ZERO);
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

    private static String sale(String id) {
        return sale(id, "\"349.90\"", "\"2026-11-16T12:15:30+02:00\"", "\"Card settlement batch\"");
    }

    private static String sale(String id, String signedAmount, String timestamp, String itemSummary) {
        return "{\"saleId\":\"" + id + "\",\"signedAmount\":" + signedAmount + ",\"currency\":\"ZAR\",\"timestamp\":"
                + timestamp + ",\"terminalId\":\"T-0007\",\"itemSummary\":" + itemSummary + "}";
    }

    /** Appends a sale; returns its id. */
    private String add(String id, String json) {
        sales.add(new Held(id, json));
        return id;
    }

    private String add(String json) {
        return add(UUID.randomUUID().toString(), json);
    }

    private void addSales(int count) {
        for (int i = 0; i < count; i++) {
            String id = "POS-%06d".formatted(nextSeq);
            nextSeq += 3;
            add(id, sale(id));
        }
    }

    private static List<String> ids(SourcePage page) {
        return page.candidates().stream().map(CanonicalCandidate::sourceTxnId).toList();
    }

    private static Normalisation normalise(CanonicalCandidate candidate) {
        return candidate.normalise(Source.POS, CUSTOMER);
    }

    private static CanonicalTransaction accepted(CanonicalCandidate candidate) {
        return ((Normalisation.Accepted) normalise(candidate)).transaction();
    }

    @Test
    void readsThePosSource() {
        assertThat(source.source()).isEqualTo(Source.POS);
    }

    @Test
    void mapsEachFieldOfASaleAndConvertsTheOffsetToUtc() {
        add("POS-000042", sale("POS-000042"));

        SourcePage page = source.fetchPage(CUSTOMER, Optional.empty());
        CanonicalCandidate candidate = page.candidates().getFirst();

        assertThat(candidate).isEqualTo(new CanonicalCandidate(
                "POS-000042", "349.90", "ZAR", Direction.CREDIT, "2026-11-16T12:15:30+02:00", null,
                "Card settlement batch", null, null));
        assertThat(page.nextCursor()).contains("POS-000042");
        CanonicalTransaction transaction = accepted(candidate);
        assertThat(transaction.source()).isEqualTo(Source.POS);
        assertThat(transaction.sourceTxnId()).isEqualTo("POS-000042");
        assertThat(transaction.amount()).isEqualTo(new BigDecimal("349.9000"));
        assertThat(transaction.currency()).isEqualTo("ZAR");
        assertThat(transaction.direction()).isEqualTo(Direction.CREDIT);
        assertThat(transaction.transactedAt()).isEqualTo(Instant.parse("2026-11-16T10:15:30Z"));
        assertThat(transaction.mcc()).isNull();
        assertThat(transaction.maskedCardRef()).isNull();
    }

    @Test
    void aNegativeAmountIsADebitOfItsMagnitudeAndAPositiveOneACredit() {
        add("REFUND", sale("REFUND", "\"-120.50\"", "\"2026-11-16T12:15:30+02:00\"", "\"Refund - returned item\""));
        add("SETTLE", sale("SETTLE", "\"349.90\"", "\"2026-11-16T12:15:30+02:00\"", "\"Cash sales settlement\""));
        add("BIG", sale("BIG", "\"-1234567.89\"", "\"2026-11-16T12:15:30+02:00\"", "\"Acquirer fee\""));

        List<CanonicalCandidate> candidates = source.fetchPage(CUSTOMER, Optional.empty()).candidates();

        assertThat(candidates).extracting(CanonicalCandidate::amount).containsExactly("120.50", "349.90", "1234567.89");
        assertThat(candidates).extracting(CanonicalCandidate::direction)
                .containsExactly(Direction.DEBIT, Direction.CREDIT, Direction.DEBIT);
        assertThat(accepted(candidates.get(0)).amount()).isEqualTo(new BigDecimal("120.5000"));
        assertThat(accepted(candidates.get(2)).amount()).isEqualTo(new BigDecimal("1234567.8900"));
    }

    @Test
    void aTimeJustAfterMidnightAtPlusTwoIsThePreviousDayInUtc() {
        add("LATE", sale("LATE", "\"1.00\"", "\"2026-11-16T00:30:00+02:00\"", "\"x\""));

        CanonicalCandidate candidate = source.fetchPage(CUSTOMER, Optional.empty()).candidates().getFirst();

        assertThat(candidate.localZone()).isNull();
        assertThat(accepted(candidate).transactedAt()).isEqualTo(Instant.parse("2026-11-15T22:30:00Z"));
    }

    @Test
    void descriptionIsTheItemSummaryAndNullWhenMissingOrBlank() {
        add("NULL", sale("NULL", "\"1.00\"", "\"2026-11-16T12:15:30+02:00\"", "null"));
        add("BLANK", sale("BLANK", "\"1.00\"", "\"2026-11-16T12:15:30+02:00\"", "\" \""));
        add("NUMBER", sale("NUMBER", "\"1.00\"", "\"2026-11-16T12:15:30+02:00\"", "42"));
        add("KEPT", sale("KEPT", "\"1.00\"", "\"2026-11-16T12:15:30+02:00\"", "\" QR payment settlement \""));

        List<CanonicalCandidate> candidates = source.fetchPage(CUSTOMER, Optional.empty()).candidates();

        assertThat(candidates).extracting(CanonicalCandidate::description)
                .containsExactly(null, null, null, " QR payment settlement ");
    }

    @Test
    void badSalesBecomeRejectedCandidatesAndNeverFailThePage() {
        add("GOOD-1", sale("GOOD-1"));
        add("NUMBER-AMOUNT", sale("NUMBER-AMOUNT", "12.5", "\"2026-11-16T12:15:30+02:00\"", "\"x\""));
        add("TEXT-AMOUNT", sale("TEXT-AMOUNT", "\"twelve\"", "\"2026-11-16T12:15:30+02:00\"", "\"x\""));
        add("PLUS-AMOUNT", sale("PLUS-AMOUNT", "\"+12.50\"", "\"2026-11-16T12:15:30+02:00\"", "\"x\""));
        add("DOUBLE-MINUS", sale("DOUBLE-MINUS", "\"--12.50\"", "\"2026-11-16T12:15:30+02:00\"", "\"x\""));
        add("ZERO", sale("ZERO", "\"0.00\"", "\"2026-11-16T12:15:30+02:00\"", "\"x\""));
        add("MINUS-ZERO", sale("MINUS-ZERO", "\"-0.00\"", "\"2026-11-16T12:15:30+02:00\"", "\"x\""));
        add("NO-OFFSET", sale("NO-OFFSET", "\"1.00\"", "\"2026-11-16T12:15:30\"", "\"x\""));
        add("NUMBER-TIME", sale("NUMBER-TIME", "\"1.00\"", "1763280930000", "\"x\""));
        add("NO-CURRENCY", sale("NO-CURRENCY").replace("\"currency\":\"ZAR\",", ""));
        add("{\"saleId\":42,\"signedAmount\":\"1.00\",\"currency\":\"ZAR\",\"timestamp\":\"2026-11-16T12:15:30+02:00\"}");
        add("\"not an object\"");
        add("GOOD-2", sale("GOOD-2"));

        SourcePage page = source.fetchPage(CUSTOMER, Optional.empty());

        assertThat(page.candidates()).hasSize(13);
        assertThat(page.nextCursor()).contains("GOOD-2");
        assertThat(page.candidates().get(1).amount()).isNull();
        assertThat(page.candidates().get(1).direction()).isNull();
        assertThat(page.candidates().get(5)).extracting(CanonicalCandidate::amount, CanonicalCandidate::direction)
                .containsExactly("0.00", Direction.CREDIT);
        assertThat(page.candidates().get(6)).extracting(CanonicalCandidate::amount, CanonicalCandidate::direction)
                .containsExactly("0.00", Direction.DEBIT);
        List<Normalisation> results = page.candidates().stream().map(PosTransactionSourceTest::normalise).toList();
        assertThat(results.get(0)).isInstanceOf(Normalisation.Accepted.class);
        assertThat(results.get(1)).isEqualTo(new Normalisation.Rejected("NUMBER-AMOUNT", RejectionReason.UNREADABLE_AMOUNT));
        assertThat(results.get(2)).isEqualTo(new Normalisation.Rejected("TEXT-AMOUNT", RejectionReason.UNREADABLE_AMOUNT));
        assertThat(results.get(3)).isEqualTo(new Normalisation.Rejected("PLUS-AMOUNT", RejectionReason.UNREADABLE_AMOUNT));
        assertThat(results.get(4)).isEqualTo(new Normalisation.Rejected("DOUBLE-MINUS", RejectionReason.UNREADABLE_AMOUNT));
        assertThat(results.get(5)).isEqualTo(new Normalisation.Rejected("ZERO", RejectionReason.NON_POSITIVE_AMOUNT));
        assertThat(results.get(6)).isEqualTo(new Normalisation.Rejected("MINUS-ZERO", RejectionReason.NON_POSITIVE_AMOUNT));
        assertThat(results.get(7)).isEqualTo(new Normalisation.Rejected("NO-OFFSET", RejectionReason.UNREADABLE_TIMESTAMP));
        assertThat(results.get(8)).isEqualTo(new Normalisation.Rejected("NUMBER-TIME", RejectionReason.UNREADABLE_TIMESTAMP));
        assertThat(results.get(9)).isEqualTo(new Normalisation.Rejected("NO-CURRENCY", RejectionReason.UNKNOWN_CURRENCY));
        assertThat(results.get(10)).isEqualTo(new Normalisation.Rejected(null, RejectionReason.MISSING_TRANSACTION_ID));
        assertThat(results.get(11)).isEqualTo(new Normalisation.Rejected(null, RejectionReason.MISSING_TRANSACTION_ID));
        assertThat(results.get(12)).isInstanceOf(Normalisation.Accepted.class);
    }

    @Test
    void firstFetchSendsNoStartingAfterAndAsksForTheLargestPage() {
        source.fetchPage(CUSTOMER, Optional.empty());

        assertThat(requests).singleElement().isEqualTo(new Received(SALES_PATH, Map.of("pageLimit", "100")));
        assertThat(PosTransactionSource.PAGE_LIMIT).isEqualTo(100);
    }

    @Test
    void theCursorIsSentBackAsStartingAfterAndTheLastSaleIdBecomesTheCursor() {
        addSales(3);

        SourcePage first = source.fetchPage(CUSTOMER, Optional.empty());
        assertThat(ids(first)).containsExactly("POS-000001", "POS-000004", "POS-000007");
        assertThat(first.nextCursor()).contains("POS-000007");

        assertThat(source.fetchPage(CUSTOMER, first.nextCursor())).as("caught up").isEqualTo(SourcePage.empty());

        addSales(2);
        SourcePage second = source.fetchPage(CUSTOMER, first.nextCursor());
        assertThat(ids(second)).containsExactly("POS-000010", "POS-000013");
        assertThat(second.nextCursor()).contains("POS-000013");
        assertThat(requests).extracting(request -> request.query().get("startingAfter"))
                .containsExactly(null, "POS-000007", "POS-000007");
    }

    @Test
    void moreSalesThanOnePageAreReadOverSeveralFetchesIgnoringTheLink() {
        addSales(PosTransactionSource.PAGE_LIMIT + 1);

        SourcePage first = source.fetchPage(CUSTOMER, Optional.empty());
        SourcePage second = source.fetchPage(CUSTOMER, first.nextCursor());

        assertThat(first.candidates()).hasSize(PosTransactionSource.PAGE_LIMIT);
        assertThat(second.candidates()).hasSize(1);
        assertThat(second.nextCursor()).contains("POS-%06d".formatted(nextSeq - 3));
        // The second request is built from the cursor, not copied from the Link header.
        assertThat(requests.get(1).query())
                .isEqualTo(Map.of("pageLimit", "100", "startingAfter", first.nextCursor().orElseThrow()));
    }

    @Test
    void aCursorWithReservedCharactersIsEncoded() {
        String odd = "POS 1&x=+y/z";
        add(odd, sale(odd));
        add("NEXT", sale("NEXT"));

        SourcePage page = source.fetchPage(CUSTOMER, Optional.of(odd));

        assertThat(ids(page)).containsExactly("NEXT");
        assertThat(requests.getFirst().query()).containsEntry("startingAfter", odd).containsEntry("pageLimit", "100");
    }

    @Test
    void anEmptyArrayIsAnEmptyPageWhateverTheLink() {
        responder = request -> new Response(200, "[]", "<" + SALES_PATH + "?startingAfter=X>; rel=\"next\"", Duration.ZERO);

        assertThat(source.fetchPage(CUSTOMER, Optional.of("POS-000012"))).isEqualTo(SourcePage.empty());
    }

    @Test
    void anEmptyCursorFailsTheFetchWithoutARequest() {
        Optional<String> empty = Optional.of("");

        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, empty)).isInstanceOf(NonTransientSourceException.class);
        assertThat(requests).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "[%s,{\"signedAmount\":\"1.00\"}]",
        "[%s,{\"saleId\":null}]",
        "[%s,{\"saleId\":42}]",
        "[%s,{\"saleId\":\"\"}]",
        "[%s,\"POS-000099\"]",
        "[%s,null]"
    })
    void aPageWhoseLastSaleHasNoStringSaleIdFailsTheFetch(String template) {
        responder = request -> Response.ok(template.formatted(sale("POS-000001")));
        Optional<String> noCursor = Optional.empty();

        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, noCursor))
                .isInstanceOf(NonTransientSourceException.class)
                .hasMessageNotContaining("POS-0000")
                .hasMessageNotContaining("127.0.0.1")
                .hasMessageNotContaining(CUSTOMER.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "not json " + BODY_MARKER, "[", "{}", "{\"sales\":[]}", "\"" + BODY_MARKER + "\"", "null", "42", ""
    })
    void aBodyThatIsNotAJsonArrayFailsTheFetchWithoutQuotingIt(String body) {
        responder = request -> Response.ok(body);
        Optional<String> noCursor = Optional.empty();

        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, noCursor))
                .isInstanceOf(NonTransientSourceException.class)
                .hasMessageNotContaining(BODY_MARKER)
                .hasMessageNotContaining("not json")
                .hasMessageNotContaining("127.0.0.1");
    }

    @Test
    void aCursorTheSourceDoesNotKnowFailsTheFetchWithoutTheUrlOrIds() {
        addSales(2);
        Optional<String> stale = Optional.of("POS-777777");

        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, stale))
                .isInstanceOf(NonTransientSourceException.class)
                .hasMessageContaining("400")
                .hasMessageNotContaining("POS-777777")
                .hasMessageNotContaining("127.0.0.1")
                .hasMessageNotContaining(baseUrl)
                .hasMessageNotContaining(CUSTOMER.toString());
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 503, 404, 400, 302})
    void nonSuccessStatusFailsTheFetchWithoutTheUrlOrBody(int status) {
        responder = request -> new Response(
                status, "{\"error\":\"invalid_request\",\"message\":\"" + BODY_MARKER + "\"}", null, Duration.ZERO);
        Optional<String> noCursor = Optional.empty();

        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, noCursor))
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
        addSales(1);
        Responder serve = responder;
        responder = request -> new Response(200, serve.answer(request).body(), null, Duration.ofSeconds(5));
        Optional<String> noCursor = Optional.empty();

        long started = System.nanoTime();
        assertThatThrownBy(() -> source.fetchPage(CUSTOMER, noCursor))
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
        PosTransactionSource unreachable = new PosTransactionSource(new PosSourceSettings(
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
        assertThatThrownBy(() -> new PosSourceSettings(withQuery, second, second))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PosSourceSettings(withoutScheme, second, second))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PosSourceSettings(valid, Duration.ZERO, second))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PosSourceSettings(valid, second, negative))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
