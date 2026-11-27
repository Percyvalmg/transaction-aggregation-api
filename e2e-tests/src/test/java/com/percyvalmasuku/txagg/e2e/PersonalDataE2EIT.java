package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntSupplier;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * No personal data in telemetry (Story 7.1, AD-14): after the pipeline runs for every demo customer
 * (records of all four sources emitted, ingested, categorised and projected; the API listed,
 * searched by description and read by id; a sync), no demo description, card reference, user name,
 * first or last name or display name appears in any span the services exported to Tempo during the
 * run, nor in any line of the {@code ingestion-service}, {@code categoriser-service},
 * {@code query-api} and {@code mock-sources} container logs, nor in any label value Prometheus holds
 * (metric tags). Each value is also looked for URL-encoded (spaces as {@code +} and as {@code %20})
 * and JSON-escaped. The run's traces are searched window by window, each window halved until its
 * search returns fewer traces than the limit, so none is left unscanned.
 *
 * <p>The values looked for are read from where they live: descriptions and masked card references
 * from the API, user and person names from the Keycloak realm file, display names from the demo
 * fixture. The demo first name, {@code Demo}, is looked for only as part of a full name: on its own
 * it is also the start of several merchant names, which are looked for as descriptions. A failure
 * names the kind of value and where it was found, never the value itself.
 */
class PersonalDataE2EIT {

    private static final List<String> USERS = List.of("demo-spaza", "demo-salon", "demo-courier");
    private static final List<String> SERVICES =
            List.of("ingestion-service", "categoriser-service", "query-api", "mock-sources");
    private static final Pattern SOURCE_CARD_REF = Pattern.compile("XXXX-XXXX-XXXX-\\d{4}");
    private static final Pattern MASKED_CARD_REF = Pattern.compile("\\*{4}\\d{4}");
    /** A description's part (counterparty or reference) is looked for on its own from this length. */
    private static final int SHORTEST_PART = 10;
    private static final Duration ARRIVAL = Duration.ofMinutes(2);
    private static final Duration TRACED = Duration.ofMinutes(2);
    /** Longer than a span batch, Tempo's indexing and a metric export step together. */
    private static final Duration SETTLED = Duration.ofSeconds(20);
    private static final int TRACES = 500;

    @Test
    void noDemoPersonalDataReachesAnExportedSpanOrAServiceLog() {
        Instant runStart = Instant.now().minus(Duration.ofMinutes(1));
        Map<String, Set<String>> forbidden = new LinkedHashMap<>();
        String lastTransactionId = null;

        for (String user : USERS) {
            String token = Keycloak.userToken(user);
            String customerId = Keycloak.claims(token).path("customer_id").asString();
            Instant transactedAt = Instant.now().minus(Duration.ofDays(11)).truncatedTo(ChronoUnit.SECONDS);
            MockSources.emitForEverySource(customerId, 1, transactedAt);
            Await.until(user + "'s emitted records are categorised", ARRIVAL, () -> categorised(token, transactedAt));

            List<JsonNode> items = QueryApi.allTransactions(token);
            for (JsonNode item : items) {
                addDescription(forbidden, item.path("description").asString(""));
                add(forbidden, "card reference", item.path("maskedCardRef").asString(""));
            }
            JsonNode emitted = MockSources.emitted(items, "CARD", transactedAt).getFirst();
            lastTransactionId = emitted.path("id").asString();
            QueryApi.read(token, "/transactions/" + lastTransactionId);
            String searched = emitted.path("description").asString();
            QueryApi.read(token, "/transactions?q=" + URLEncoder.encode(searched, StandardCharsets.UTF_8));
            Syncs.awaitEnd(token, Syncs.location(Syncs.request(token)));
        }
        // The run's window is fixed here: everything it scans was caused by the requests above.
        Instant runEnd = Instant.now().plusSeconds(1);
        addPeople(forbidden);
        assertThat(forbidden.get("description")).as("descriptions read from the API").isNotEmpty();
        assertThat(forbidden.get("card reference")).as("card references read from the API").isNotEmpty();

        // The run's last transaction is traced end to end before the spans are read.
        String last = lastTransactionId;
        Await.until("the run's spans reach Tempo", TRACED,
                () -> !Tempo.search("{ span.transactionId = \"" + last + "\" && kind = consumer }", runStart, 1)
                        .isEmpty());

        // Spans leave a service in batches and Tempo indexes them a little later; metrics go at the next
        // export step. Scan only once the run's traces have stopped arriving for longer than both.
        String query = "{ resource.service.name =~ \"" + String.join("|", SERVICES)
                + "\" && name !~ \".*actuator.*\" }";
        awaitSettled(() -> tracesOfRun(query, runStart, runEnd).size());

        List<String> findings = new ArrayList<>();
        int spans = 0;
        Set<String> traces = tracesOfRun(query, runStart, runEnd);
        assertThat(traces).as("traces of the run").isNotEmpty();
        for (String traceId : traces) {
            for (Tempo.Span span : Tempo.trace(traceId)) {
                spans++;
                for (String text : span.texts()) {
                    scan(text, forbidden).forEach(kind -> findings.add(
                            kind + " in span '" + span.name() + "' of " + span.service() + " (trace " + traceId + ")"));
                }
            }
        }
        assertThat(spans).as("spans of the run").isPositive();

        for (String service : SERVICES) {
            List<String> lines = Stack.compose("logs", "--no-color", "--no-log-prefix", service);
            assertThat(lines).as("log lines of %s", service).isNotEmpty();
            for (int number = 0; number < lines.size(); number++) {
                int line = number + 1;
                scan(lines.get(number), forbidden).forEach(kind -> findings.add(
                        kind + " in the log of " + service + ", line " + line));
            }
        }

        int labels = 0;
        for (String label : Prometheus.labelNames()) {
            for (String value : Prometheus.labelValues(label)) {
                labels++;
                scan(value, forbidden).forEach(kind -> findings.add(kind + " in a value of metric label '" + label + "'"));
            }
        }
        assertThat(labels).as("metric label values").isPositive();

        assertThat(findings).as("personal data found in %d spans of %d traces, the logs of %s and %d metric label values",
                spans, traces.size(), SERVICES, labels).isEmpty();
    }

    /** Waits until {@code count} has not changed for {@link #SETTLED}. */
    private static void awaitSettled(IntSupplier count) {
        int[] last = {-1};
        Instant[] since = {Instant.now()};
        Await.until("the run's spans stop arriving", TRACED, () -> {
            int now = count.getAsInt();
            if (now != last[0]) {
                last[0] = now;
                since[0] = Instant.now();
                return false;
            }
            return !Instant.now().isBefore(since[0].plus(SETTLED));
        });
    }

    /**
     * The ids of every trace matching {@code query} between {@code from} and {@code to}: a window
     * whose search returns the limit is split in two and each half searched, so no trace of the run
     * is left unscanned; fails if one second alone holds the limit.
     */
    private static Set<String> tracesOfRun(String query, Instant from, Instant to) {
        List<String> found = Tempo.search(query, from, to, TRACES);
        if (found.size() < TRACES) {
            return new LinkedHashSet<>(found);
        }
        long seconds = Duration.between(from, to).toSeconds();
        if (seconds <= 1) {
            fail("%d traces or more in one second from %s: some would go unscanned", TRACES, from);
        }
        Instant middle = from.plusSeconds(seconds / 2);
        Set<String> traces = tracesOfRun(query, from, middle);
        traces.addAll(tracesOfRun(query, middle, to));
        return traces;
    }

    private static boolean categorised(String token, Instant transactedAt) {
        List<JsonNode> items = QueryApi.allTransactions(token);
        return MockSources.SOURCES.stream().allMatch(source -> {
            List<JsonNode> emitted = MockSources.emitted(items, source, transactedAt);
            return emitted.size() == 1
                    && "CATEGORISED".equals(emitted.getFirst().path("categorisationStatus").asString());
        });
    }

    /** The kinds of personal data {@code text} holds; never the values themselves. */
    private static Set<String> scan(String text, Map<String, Set<String>> forbidden) {
        Set<String> kinds = new LinkedHashSet<>();
        forbidden.forEach((kind, values) -> {
            if (values.stream().anyMatch(text::contains)) {
                kinds.add(kind);
            }
        });
        if (SOURCE_CARD_REF.matcher(text).find() || MASKED_CARD_REF.matcher(text).find()) {
            kinds.add("card reference");
        }
        return kinds;
    }

    private static void addDescription(Map<String, Set<String>> forbidden, String description) {
        add(forbidden, "description", description);
        for (String part : description.split(" \\| ")) {
            if (part.strip().length() >= SHORTEST_PART) {
                add(forbidden, "description", part.strip());
            }
        }
    }

    /** User names, last names and full names from the realm file; display names from the fixture. */
    private static void addPeople(Map<String, Set<String>> forbidden) {
        JsonNode realm;
        try {
            realm = JsonMapper.shared().readTree(Files.readString(Stack.ROOT.resolve("infra/keycloak/txagg-realm.json")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        for (JsonNode user : realm.path("users")) {
            add(forbidden, "user name", user.path("username").asString(""));
            add(forbidden, "last name", user.path("lastName").asString(""));
            add(forbidden, "full name", (user.path("firstName").asString("") + " "
                    + user.path("lastName").asString("")).strip());
        }
        DemoFixture.displayNames().forEach(name -> add(forbidden, "display name", name));
        assertThat(forbidden.get("user name")).as("user names of the realm").containsAll(USERS);
    }

    /** {@code value} under {@code kind}, as it is and as URL-encoded and JSON-escaped text would hold it. */
    private static void add(Map<String, Set<String>> forbidden, String kind, String value) {
        if (!value.isBlank()) {
            forbidden.computeIfAbsent(kind, _ -> new LinkedHashSet<>()).addAll(variants(value));
        }
    }

    private static Set<String> variants(String value) {
        Set<String> variants = new LinkedHashSet<>();
        variants.add(value);
        String urlEncoded = URLEncoder.encode(value, StandardCharsets.UTF_8);
        variants.add(urlEncoded);
        variants.add(urlEncoded.replace("+", "%20"));
        String quoted = JsonMapper.shared().writeValueAsString(value);
        String jsonEscaped = quoted.substring(1, quoted.length() - 1);
        variants.add(jsonEscaped);
        variants.add(jsonEscaped.replace("/", "\\/"));
        return variants;
    }
}
