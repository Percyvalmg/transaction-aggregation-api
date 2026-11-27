package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleRequest;
import com.atlassian.oai.validator.model.SimpleResponse;
import io.micrometer.common.KeyValue;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Search, {@code q} on {@code GET /transactions} (Story 5.3, ADR 0017), over HTTP with signed test
 * tokens: a case-insensitive substring match on the description, with {@code %}, {@code _} and
 * {@code \} matched literally, combined with the filters, paged, bound to its cursor, bounded to 2 to
 * 100 code points, scoped to the customer, conforming to the committed description, and never
 * written to a log line, an observation or a meter.
 */
@ExtendWith(OutputCaptureExtension.class)
class TransactionSearchApiIT {

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();
    private static final TestTokens TOKENS = TestTokens.start();
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Africa/Johannesburg");
    private static final String PROBLEM_JSON = "application/problem+json";
    private static final String COLUMNS = "transaction_id, customer_id, source, source_txn_id, amount, currency,"
            + " direction, transacted_at, business_date, description, mcc, masked_card_ref, category_code,"
            + " categorisation_status, ruleset_version, overridden_at";
    /** Found in no other text of the service: if it shows up in telemetry, the search put it there. */
    private static final String MARKER = "Qx7Zebrafinch";

    /** The seeded transactions of {@link #customer}; the other customer has copies of them. */
    private static final List<Seed> SEEDED = List.of(
            new Seed("Woolworths Rosebank", "CARD", "DEBIT", "2026-11-10T08:00:00Z"),
            new Seed("WOOLWORTHS FOOD", "CARD", "DEBIT", "2026-11-11T08:00:00Z"),
            new Seed("Monthly bank fee", "EFT", "DEBIT", "2026-11-09T08:00:00Z"),
            new Seed("50% off", "POS", "DEBIT", "2026-11-08T08:00:00Z"),
            new Seed("500 off", "POS", "DEBIT", "2026-11-08T09:00:00Z"),
            new Seed("ref_1", "EFT", "CREDIT", "2026-11-07T08:00:00Z"),
            new Seed("ref21", "EFT", "CREDIT", "2026-11-07T09:00:00Z"),
            new Seed("EFT to landlord", "EFT", "DEBIT", "2026-11-12T08:00:00Z"),
            new Seed("EFT from client", "EFT", "CREDIT", "2026-11-12T09:00:00Z"),
            new Seed("eft fee", "EFT", "DEBIT", "2026-10-30T08:00:00Z"),
            new Seed("path a\\b", "EFT", "DEBIT", "2026-11-06T08:00:00Z"),
            new Seed("path ab", "EFT", "DEBIT", "2026-11-06T09:00:00Z"),
            new Seed("Café Élan", "CARD", "DEBIT", "2026-11-05T08:00:00Z"),
            new Seed("Marker " + MARKER, "CARD", "DEBIT", "2026-11-04T08:00:00Z"));

    private static ApiContext api;
    private static UUID customer;
    private static UUID other;
    private static List<Row> rows;
    private static final List<String> OBSERVED = new CopyOnWriteArrayList<>();

    @BeforeAll
    static void start() throws Exception {
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.putAll(TOKENS.properties());
        api = ApiContext.start(properties);
        api.bean(ObservationRegistry.class).observationConfig().observationHandler(new Recorder());
        customer = UUID.randomUUID();
        other = UUID.randomUUID();
        rows = new ArrayList<>();
        for (Seed seed : SEEDED) {
            rows.add(new Row(insert(customer, seed), seed));
            insert(other, seed);
        }
    }

    @AfterAll
    static void stop() {
        if (api != null) {
            api.close();
        }
        TOKENS.close();
    }

    // --- Matching -------------------------------------------------------------------------------

    static Stream<Arguments> searches() {
        return Stream.of(
                search("q=woolWorths", seed -> seed.description().toLowerCase().contains("woolworths")),
                search("q=bank", seed -> seed.description().toLowerCase().contains("bank")),
                search("q=0%25", seed -> seed.description().equals("50% off")),
                search("q=f_1", seed -> seed.description().equals("ref_1")),
                search("q=a%5Cb", seed -> seed.description().equals("path a\\b")),
                search("q=%25%25", seed -> false),
                search("q=__", seed -> false),
                search("q=" + URLEncoder.encode("café", StandardCharsets.UTF_8),
                        seed -> seed.description().equals("Café Élan")),
                search("q=" + URLEncoder.encode("éL", StandardCharsets.UTF_8),
                        seed -> seed.description().equals("Café Élan")),
                search("q=eft&direction=DEBIT&from=2026-11-01",
                        seed -> seed.description().toLowerCase().contains("eft") && seed.direction().equals("DEBIT")
                                && !seed.businessDate().isBefore(LocalDate.parse("2026-11-01"))),
                search("q=off&source=POS&to=2026-11-08", seed -> seed.description().endsWith("off")),
                search("q=nothing+like+it", seed -> false));
    }

    private static Arguments search(String query, Predicate<Seed> matches) {
        return Arguments.of(query, matches);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("searches")
    void returnsExactlyTheCustomersMatchingTransactionsNewestFirst(String query, Predicate<Seed> matches)
            throws Exception {
        List<UUID> expected = rows.stream()
                .filter(row -> matches.test(row.seed()))
                .sorted(NEWEST_FIRST)
                .map(Row::id)
                .toList();

        JsonNode page = json(api.get("/transactions?" + query, bearer(customer)));

        assertThat(ids(page)).containsExactlyElementsOf(expected);
        assertThat(page.get("nextCursor").isNull()).isTrue();
    }

    @Test
    void bothCasesOfAMerchantAreFound() throws Exception {
        JsonNode page = json(api.get("/transactions?q=woolWorths", bearer(customer)));

        assertThat(page.get("items").valueStream().map(item -> item.get("description").asString()))
                .containsExactly("WOOLWORTHS FOOD", "Woolworths Rosebank");
    }

    @Test
    void anotherCustomersMatchingRowsAreNeverReturned() throws Exception {
        UUID stranger = UUID.randomUUID();

        JsonNode none = json(api.get("/transactions?q=woolworths&customerId=" + customer, bearer(stranger)));
        JsonNode own = json(api.get("/transactions?q=woolworths", bearer(other)));

        assertThat(none.get("items").size()).isZero();
        assertThat(ids(own)).hasSize(2).doesNotContainAnyElementsOf(rows.stream().map(Row::id).toList());
    }

    // --- Pagination -----------------------------------------------------------------------------

    @Test
    void pagingASearchReturnsEveryMatchOnceInOrder() throws Exception {
        UUID paged = UUID.randomUUID();
        List<UUID> expected = seedPaged(paged);

        List<Integer> sizes = new ArrayList<>();
        List<UUID> seen = new ArrayList<>();
        String cursor = null;
        do {
            JsonNode page = json(api.get("/transactions?q=ab&limit=2" + (cursor == null ? "" : "&cursor=" + cursor),
                    bearer(paged)));
            sizes.add(page.get("items").size());
            seen.addAll(ids(page));
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asString();
        } while (cursor != null);

        assertThat(sizes).containsExactly(2, 2, 1);
        assertThat(seen).containsExactlyElementsOf(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"q=cd&", "", "q=AB&", "q=ab+&", "source=EFT&"})
    void aCursorSentWithAnotherOrNoSearchIsRefusedNamingTheCursor(String otherQuery) throws Exception {
        UUID paged = UUID.randomUUID();
        seedPaged(paged);
        String cursor = json(api.get("/transactions?q=ab&limit=2", bearer(paged))).get("nextCursor").asString();

        HttpResponse<String> same = api.get("/transactions?q=ab&limit=2&cursor=" + cursor, bearer(paged));
        HttpResponse<String> response = api.get("/transactions?" + otherQuery + "cursor=" + cursor, bearer(paged));

        assertThat(same.statusCode()).as(same.body()).isEqualTo(200);
        assertInvalid(response, "cursor");
    }

    /** Five transactions whose description contains {@code ab}, beside five that do not; the five, newest first. */
    private static List<UUID> seedPaged(UUID owner) throws Exception {
        List<Row> matches = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Instant at = Instant.parse("2026-11-10T08:00:00Z").plusSeconds(60L * i);
            Seed match = new Seed("Tab " + i, "EFT", "DEBIT", at.toString());
            matches.add(new Row(insert(owner, match), match));
            insert(owner, new Seed("Other " + i, "EFT", "DEBIT", at.plusSeconds(30).toString()));
        }
        return matches.stream().sorted(NEWEST_FIRST).map(Row::id).toList();
    }

    // --- Bounds ---------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"q=a", "q=", "q=%C3%A9", "q=%F0%9F%98%80", "q=a%00b", "LONG"})
    void aSearchOutsideTwoToAHundredCodePointsOrWithANulIsRefusedNamingQ(String query) throws Exception {
        String sent = query.equals("LONG") ? "q=" + MARKER.repeat(8).substring(0, 101) : query;

        HttpResponse<String> response = api.get("/transactions?" + sent, bearer(customer));

        assertInvalid(response, "q");
        assertThat(response.body()).doesNotContain(MARKER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ab", "%C3%A9%C3%A8", "%F0%9F%98%80%F0%9F%98%80", "HUNDRED", "HUNDRED_EMOJI"})
    void aSearchOfTwoToAHundredCodePointsIsServed(String q) throws Exception {
        String sent = switch (q) {
            case "HUNDRED" -> "x".repeat(100);
            case "HUNDRED_EMOJI" -> URLEncoder.encode("😀".repeat(100), StandardCharsets.UTF_8);
            default -> q;
        };

        HttpResponse<String> response = api.get("/transactions?q=" + sent, bearer(customer));

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }

    // --- The committed description --------------------------------------------------------------

    @Test
    void aSearchAndARefusalConformToTheCommittedDescription() throws Exception {
        OpenApiInteractionValidator validator = OpenApiInteractionValidator
                .createForInlineApiSpecification(Files.readString(ComposeFile.path(OpenApiDocumentIT.COMMITTED)))
                .build();

        HttpResponse<String> page = api.get("/transactions?q=woolworths&source=CARD&limit=1", bearer(customer));
        HttpResponse<String> refusal = api.get("/transactions?q=a", bearer(customer));

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(refusal.statusCode()).isEqualTo(400);
        for (HttpResponse<String> response : List.of(page, refusal)) {
            SimpleResponse.Builder built = SimpleResponse.Builder.status(response.statusCode())
                    .withContentType(response.headers().firstValue("Content-Type").orElseThrow())
                    .withBody(response.body());
            assertThat(validator.validateResponse("/transactions", Request.Method.GET, built.build()).getMessages())
                    .as(response.body())
                    .isEmpty();
        }
        assertThat(validator.validateRequest(searchRequest("woolworths")).getMessages()).as("the request conforms")
                .isEmpty();
        assertThat(validator.validateRequest(searchRequest("a")).hasErrors()).as("minLength is documented").isTrue();
        assertThat(validator.validateRequest(searchRequest("x".repeat(101))).hasErrors())
                .as("maxLength is documented")
                .isTrue();
    }

    private static Request searchRequest(String q) {
        return SimpleRequest.Builder.get("/transactions")
                .withQueryParam("q", q)
                .withHeader("Authorization", "Bearer x")
                .build();
    }

    // --- Telemetry ------------------------------------------------------------------------------

    @Test
    void theSearchTextReachesNoLogLineObservationOrMeter(CapturedOutput output) throws Exception {
        String lower = MARKER.toLowerCase();
        // The seeding wrote the marker into the database; only what serving the searches writes counts.
        int served = output.getAll().length();
        OBSERVED.clear();
        JsonNode found = json(api.get("/transactions?q=" + lower, bearer(customer)));
        json(api.get("/transactions?q=" + MARKER + "&source=CARD&limit=1", bearer(customer)));
        api.get("/transactions?q=" + MARKER.repeat(8), bearer(customer));
        api.get("/transactions?q=" + lower + "&cursor=bogus", bearer(customer));
        api.get("/transactions?q=" + lower, "Authorization", "Bearer not-a-token");

        assertThat(found.get("items").size()).as("the search found its row").isEqualTo(1);
        List<String> observed = List.copyOf(OBSERVED);
        assertThat(observed).as("observations were recorded, none with the search text")
                .anySatisfy(entry -> assertThat(entry).contains("/transactions"))
                .allSatisfy(entry -> assertThat(entry).doesNotContainIgnoringCase(MARKER));
        MeterRegistry meters = api.bean(MeterRegistry.class);
        List<String> meterIds = meters.getMeters().stream().map(Meter::getId).map(Object::toString).toList();
        assertThat(meterIds).as("meters were recorded, none with the search text")
                .anySatisfy(id -> assertThat(id).contains("/transactions"))
                .allSatisfy(id -> assertThat(id).doesNotContainIgnoringCase(MARKER));
        String control = "search-it-control-" + UUID.randomUUID();
        LoggerFactory.getLogger(TransactionSearchApiIT.class).warn(control);
        assertThat(output.getAll().substring(served)).as("the service's log lines are captured, none with it")
                .contains(control)
                .doesNotContainIgnoringCase(MARKER);
    }

    /** Records every observation's name, contextual name and key values when it starts, errs and stops. */
    private static final class Recorder implements ObservationHandler<Observation.Context> {

        @Override
        public void onStart(Observation.Context context) {
            capture(context);
        }

        @Override
        public void onError(Observation.Context context) {
            capture(context);
        }

        @Override
        public void onStop(Observation.Context context) {
            capture(context);
        }

        @Override
        public boolean supportsContext(Observation.Context context) {
            return true;
        }

        private static void capture(Observation.Context context) {
            StringBuilder entry = new StringBuilder()
                    .append(context.getName()).append(' ')
                    .append(context.getContextualName());
            for (KeyValue keyValue : context.getAllKeyValues()) {
                entry.append(' ').append(keyValue.getKey()).append('=').append(keyValue.getValue());
            }
            OBSERVED.add(entry.toString());
        }
    }

    // --- Helpers -------------------------------------------------------------------------------

    /** A seeded, pending transaction; its business date is its instant's date in Johannesburg. */
    record Seed(String description, String source, String direction, String at) {

        Instant transactedAt() {
            return Instant.parse(at);
        }

        LocalDate businessDate() {
            return transactedAt().atZone(BUSINESS_ZONE).toLocalDate();
        }

        @Override
        public String toString() {
            return description;
        }
    }

    private record Row(UUID id, Seed seed) {}

    private static final Comparator<Row> NEWEST_FIRST = Comparator.comparing((Row row) -> row.seed().transactedAt())
            // PostgreSQL orders uuid by its unsigned bytes, as their text sorts; UUID.compareTo does not.
            .thenComparing(row -> row.id().toString())
            .reversed();

    /** Inserts {@code seed} for {@code owner} as the superuser: the API reads what the projection wrote. */
    private static UUID insert(UUID owner, Seed seed) throws Exception {
        UUID id = UUID.randomUUID();
        boolean card = seed.source().equals("CARD");
        String description = seed.description().replace("'", "''");
        DATABASE.asAdmin("insert into query.read_transaction (" + COLUMNS + ") values ('" + id + "', '" + owner
                + "', '" + seed.source() + "', 'S-" + id + "', 10.0000, 'ZAR', '" + seed.direction() + "', '"
                + seed.at() + "', '" + seed.businessDate() + "', '" + description + "', "
                + (card ? "'5411', '****1234'" : "null, null") + ", null, 'PENDING', null, null)");
        return id;
    }

    private static String[] bearer(UUID owner) {
        return new String[] {"Authorization", "Bearer " + TOKENS.forCustomer(owner)};
    }

    private static JsonNode json(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JsonMapper.shared().readTree(response.body());
    }

    private static List<UUID> ids(JsonNode page) {
        List<UUID> ids = new ArrayList<>();
        page.get("items").forEach(item -> ids.add(UUID.fromString(item.get("id").asString())));
        return ids;
    }

    private static void assertInvalid(HttpResponse<String> response, String parameter) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith(PROBLEM_JSON));
        JsonNode problem = JsonMapper.shared().readTree(response.body());
        assertThat(problem.get("type").asString()).isEqualTo("urn:txagg:problem:invalid-parameter");
        assertThat(problem.get("parameter").asString()).isEqualTo(parameter);
    }
}
