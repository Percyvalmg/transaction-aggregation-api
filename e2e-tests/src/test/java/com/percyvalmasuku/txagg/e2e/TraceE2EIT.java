package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import tools.jackson.databind.JsonNode;

/**
 * One transaction followed in a single trace, as an operator follows it (Story 7.1): a record is
 * emitted at the mock, polled, stored, relayed, categorised and projected with no request, and its
 * trace is found in Tempo through Grafana by the transaction's id. One trace id holds, each span the
 * child of the one it follows: the ingestion unit (the root) with its source fetch (and the mock
 * source's server span under it) and its store
 * with the outbox write; the relay's publish (a child of the store span); the categoriser's consume
 * (a child of the publish) and produce (a child of the consume); and the {@code query-api}
 * projections of the ingested event (a child of the publish) and of the categorised one (a child of
 * the categoriser's produce).
 *
 * <p>The second test stops the categoriser while the record is ingested: its consume, once it is
 * back, still joins the stored trace. It stops a service for every customer, so no other e2e class
 * may run alongside this one.
 */
@Isolated
class TraceE2EIT {

    private static final String USER = "demo-courier";
    private static final String INGESTION = "ingestion-service";
    private static final String CATEGORISER = "categoriser-service";
    private static final String QUERY_API = "query-api";
    private static final String MOCK_SOURCES = "mock-sources";
    private static final String TRANSACTION_ID = "transactionId";
    private static final String CLIENT = "SPAN_KIND_CLIENT";
    private static final String SERVER = "SPAN_KIND_SERVER";
    private static final String PRODUCER = "SPAN_KIND_PRODUCER";
    private static final String CONSUMER = "SPAN_KIND_CONSUMER";
    /** The store span's name (the {@code txagg.ingestion.store} observation's contextual name). */
    private static final String STORE = "store page";
    /** The start of each ingestion unit's span name: {@code ingest <SOURCE>}. */
    private static final String UNIT_PREFIX = "ingest ";
    /** Polls every 5 s under compose.e2e.yaml; categorised and projected within seconds after. */
    private static final Duration ARRIVAL = Duration.ofMinutes(2);
    /** Spans are exported in batches every few seconds, then indexed by Tempo. */
    private static final Duration TRACED = Duration.ofMinutes(2);

    private String token;
    private String customerId;

    @BeforeEach
    void signIn() {
        token = Keycloak.userToken(USER);
        customerId = Keycloak.claims(token).path("customer_id").asString();
    }

    @Test
    void oneTraceHoldsTheFetchStoreRelayCategoriserAndBothProjectionsOfATransaction() {
        Instant transactedAt = uniqueTime(9);
        MockSources.emit("CARD", customerId, 1, transactedAt);
        String transactionId = awaitCategorised("CARD", transactedAt);

        Trace trace = awaitTrace(transactionId, Trace::complete);

        trace.assertComplete();
    }

    @Test
    void aConsumeAfterACategoriserOutageStillJoinsTheStoredTrace() {
        Instant transactedAt = uniqueTime(10);
        String transactionId;
        try {
            Stack.compose("stop", CATEGORISER);
            MockSources.emit("EFT", customerId, 1, transactedAt);
            transactionId = awaitListed("EFT", transactedAt);
            assertThat(item(transactionId).path("categorisationStatus").asString())
                    .as("awaiting categorisation while the categoriser is stopped").isEqualTo("PENDING");
        } finally {
            Stack.compose("start", CATEGORISER);
        }
        awaitCategorised("EFT", transactedAt);

        Trace trace = awaitTrace(transactionId, Trace::complete);

        trace.assertComplete();
    }

    // --- The transaction -------------------------------------------------------------------------

    /** A transaction time no other test uses: whole seconds, {@code days} back. */
    private static Instant uniqueTime(int days) {
        return Instant.now().minus(Duration.ofDays(days)).truncatedTo(ChronoUnit.SECONDS);
    }

    private Optional<JsonNode> emitted(String source, Instant transactedAt) {
        List<JsonNode> items = MockSources.emitted(QueryApi.allTransactions(token), source, transactedAt);
        return items.size() == 1 ? Optional.of(items.getFirst()) : Optional.empty();
    }

    private JsonNode item(String transactionId) {
        return QueryApi.read(token, "/transactions/" + transactionId);
    }

    private String awaitListed(String source, Instant transactedAt) {
        Await.until("the emitted " + source + " record is listed", ARRIVAL,
                () -> emitted(source, transactedAt).isPresent());
        return emitted(source, transactedAt).orElseThrow().path("id").asString();
    }

    private String awaitCategorised(String source, Instant transactedAt) {
        Await.until("the emitted " + source + " record is categorised", ARRIVAL, () -> emitted(source, transactedAt)
                .map(item -> "CATEGORISED".equals(item.path("categorisationStatus").asString()))
                .orElse(false));
        return emitted(source, transactedAt).orElseThrow().path("id").asString();
    }

    // --- The trace -------------------------------------------------------------------------------

    /**
     * Polls Tempo, through Grafana, for the traces holding a span tagged with the transaction's id
     * until one holds everything {@code wanted} asks; fails naming the services and spans it saw.
     */
    private static Trace awaitTrace(String transactionId, Predicate<Trace> wanted) {
        String query = "{ span." + TRANSACTION_ID + " = \"" + transactionId + "\" }";
        Instant from = Instant.now().minus(Duration.ofHours(1));
        Instant deadline = Instant.now().plus(TRACED);
        List<Trace> seen = new ArrayList<>();
        while (Instant.now().isBefore(deadline)) {
            seen.clear();
            for (String traceId : Tempo.search(query, from, 20)) {
                Trace trace = new Trace(traceId, transactionId, Tempo.trace(traceId));
                if (wanted.test(trace)) {
                    return trace;
                }
                seen.add(trace);
            }
            Await.pause();
        }
        if (seen.isEmpty()) {
            fail("no trace in Tempo holds a span with %s %s within %s", TRANSACTION_ID, transactionId, TRACED);
        }
        fail("no trace of transaction %s is complete within %s; seen: %s", transactionId, TRACED,
                seen.stream().map(Trace::summary).toList());
        return null;
    }

    /**
     * One trace's spans, read for one transaction and paired by identity: each span below is found
     * as the child ({@code parentSpanId}) of the one before it. A row resent by the relay, or a record
     * consumed again, gives several relay or consume spans; each is paired with its own children.
     */
    private record Trace(String traceId, String transactionId, List<Tempo.Span> spans) {

        private Stream<Tempo.Span> of(String service, String kind) {
            return spans.stream().filter(span -> service.equals(span.service()) && kind.equals(span.kind()));
        }

        private Optional<Tempo.Span> byId(String spanId) {
            return spans.stream().filter(span -> span.spanId().equals(spanId)).findFirst();
        }

        private static boolean childOfAny(Tempo.Span span, List<Tempo.Span> parents) {
            return parents.stream().anyMatch(parent -> parent.spanId().equals(span.parentSpanId()));
        }

        private boolean ofTransaction(Tempo.Span span) {
            return transactionId.equals(span.attribute(TRANSACTION_ID));
        }

        /** The relay's publish spans of the transaction: one per send of its outbox row. */
        List<Tempo.Span> relays() {
            return of(INGESTION, PRODUCER).filter(this::ofTransaction).toList();
        }

        /** The ingestion span that stored the page: the parent of the relay's publish span. */
        Optional<Tempo.Span> store() {
            return relays().stream()
                    .map(relay -> byId(relay.parentSpanId()))
                    .flatMap(Optional::stream)
                    .filter(span -> INGESTION.equals(span.service()) && STORE.equals(span.name()))
                    .findFirst();
        }

        /** The ingestion unit: the store span's parent. */
        Optional<Tempo.Span> unit() {
            return store().flatMap(store -> byId(store.parentSpanId()))
                    .filter(span -> INGESTION.equals(span.service()) && span.name().startsWith(UNIT_PREFIX));
        }

        /** The unit's source fetches: HTTP client spans, the unit's children (one per page). */
        List<Tempo.Span> fetches() {
            return unit().map(unit -> of(INGESTION, CLIENT)
                    .filter(span -> unit.spanId().equals(span.parentSpanId()))
                    .toList()).orElse(List.of());
        }

        /** The mock source's answer to a fetch: its HTTP server span, the fetch's child. */
        Optional<Tempo.Span> sourceServer() {
            List<Tempo.Span> fetches = fetches();
            return of(MOCK_SOURCES, SERVER).filter(span -> childOfAny(span, fetches)).findFirst();
        }

        /** The categoriser's consumes of a record the relay published. */
        List<Tempo.Span> categoriserConsumes() {
            List<Tempo.Span> relays = relays();
            return of(CATEGORISER, CONSUMER).filter(this::ofTransaction).filter(span -> childOfAny(span, relays)).toList();
        }

        /** The categoriser's produces of the categorised event, each inside one of those consumes. */
        List<Tempo.Span> categoriserProduces() {
            List<Tempo.Span> consumes = categoriserConsumes();
            return of(CATEGORISER, PRODUCER).filter(span -> childOfAny(span, consumes)).toList();
        }

        /** The projection of the ingested event: query-api's consume of a record the relay published. */
        Optional<Tempo.Span> ingestedProjection() {
            List<Tempo.Span> relays = relays();
            return of(QUERY_API, CONSUMER).filter(this::ofTransaction).filter(span -> childOfAny(span, relays)).findFirst();
        }

        /** The projection of the categorised event: query-api's consume of a record the categoriser produced. */
        Optional<Tempo.Span> categorisedProjection() {
            List<Tempo.Span> produces = categoriserProduces();
            return of(QUERY_API, CONSUMER).filter(this::ofTransaction).filter(span -> childOfAny(span, produces)).findFirst();
        }

        boolean complete() {
            return sourceServer().isPresent()
                    && !categoriserProduces().isEmpty()
                    && ingestedProjection().isPresent()
                    && categorisedProjection().isPresent();
        }

        void assertComplete() {
            assertThat(Tempo.services(spans)).as("services of trace %s", traceId)
                    .contains(INGESTION, CATEGORISER, QUERY_API, MOCK_SOURCES);
            assertThat(relays()).as("relay publish spans of the transaction; %s", summary()).isNotEmpty();
            Tempo.Span store = store().orElseThrow(() -> new AssertionError("no '" + STORE
                    + "' span is the parent of a relay span; " + summary()));
            assertThat(relays()).as("every relay span is a child of the store span")
                    .allSatisfy(relay -> assertThat(relay.parentSpanId()).isEqualTo(store.spanId()));
            Tempo.Span unit = unit().orElseThrow(() -> new AssertionError(
                    "the store span's parent is not the ingestion unit; " + summary()));
            assertThat(unit.parentSpanId()).as("the ingestion unit is the trace's root").isEmpty();
            assertThat(fetches()).as("a source fetch (HTTP client span) child of the unit; %s", summary()).isNotEmpty();
            assertThat(sourceServer()).as("the mock source's server span, child of a fetch; %s", summary()).isPresent();
            assertThat(categoriserConsumes()).as("categoriser consume, child of a relay span; %s", summary())
                    .isNotEmpty();
            assertThat(categoriserProduces()).as("categoriser produce, child of its consume; %s", summary())
                    .isNotEmpty();
            assertThat(ingestedProjection()).as("query-api ingested projection, child of a relay span; %s", summary())
                    .isPresent();
            assertThat(categorisedProjection())
                    .as("query-api categorised projection, child of the categoriser's produce; %s", summary())
                    .isPresent();
        }

        String summary() {
            return traceId + " " + spans.stream()
                    .map(span -> span.service() + ":" + span.kind() + ":" + span.name() + ":" + span.spanId()
                            + "<" + span.parentSpanId())
                    .sorted().toList();
        }
    }
}
