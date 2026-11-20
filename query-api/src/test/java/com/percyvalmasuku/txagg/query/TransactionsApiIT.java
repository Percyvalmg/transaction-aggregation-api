package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.atlassian.oai.validator.report.ValidationReport;
import java.math.BigDecimal;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The API suite of Story 1.7 over HTTP with signed test tokens (no Keycloak): tenancy, keyset
 * pagination, field mapping, versioning, and the problem body of every refusal.
 */
class TransactionsApiIT {

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();
    private static final TestTokens TOKENS = TestTokens.start();
    private static final String PROBLEM_JSON = "application/problem+json";
    private static final String BASE = "2026-11-10T08:00:00Z";

    private static ApiContext api;

    @BeforeAll
    static void start() {
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.putAll(TOKENS.properties());
        api = ApiContext.start(properties);
    }

    @AfterAll
    static void stop() {
        if (api != null) {
            api.close();
        }
        TOKENS.close();
    }

    // --- Tenancy -------------------------------------------------------------------------------

    @Test
    void listsOnlyTheTokensCustomerWhateverCustomerIdTheQueryNames() throws Exception {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        List<UUID> rowsOfA = List.of(insert(a, at(1)), insert(a, at(2)), insert(a, at(3)));
        insert(b, at(4));
        insert(b, at(5));

        HttpResponse<String> response =
                api.get("/transactions?customerId=" + b, bearer(TOKENS.forCustomer(a)));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(ids(json(response))).containsExactly(rowsOfA.get(2), rowsOfA.get(1), rowsOfA.get(0));
    }

    // --- Pagination ----------------------------------------------------------------------------

    @Test
    void followsTheCursorToTheEndReturningEveryRowOnceNewestFirstThenById() throws Exception {
        UUID customer = UUID.randomUUID();
        List<Row> rows = new ArrayList<>();
        for (int minute = 1; minute <= 5; minute++) {
            rows.add(new Row(insert(customer, at(minute)), at(minute)));
        }
        // Two rows at the same instant: ordered by id, descending.
        rows.add(new Row(insert(customer, at(3)), at(3)));
        rows.add(new Row(insert(customer, at(3)), at(3)));
        List<UUID> expected = rows.stream()
                .sorted(Comparator.comparing(Row::transactedAt)
                        // PostgreSQL orders uuid by its unsigned bytes, as their text sorts; UUID.compareTo does not.
                        .thenComparing(row -> row.id().toString())
                        .reversed())
                .map(Row::id)
                .toList();

        List<Integer> sizes = new ArrayList<>();
        List<UUID> seen = new ArrayList<>();
        String cursor = null;
        do {
            JsonNode page = json(api.get("/transactions?limit=3" + (cursor == null ? "" : "&cursor=" + cursor),
                    bearer(TOKENS.forCustomer(customer))));
            sizes.add(page.get("items").size());
            seen.addAll(ids(page));
            assertThat(page.has("nextCursor")).as("nextCursor always written").isTrue();
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asString();
        } while (cursor != null);

        assertThat(sizes).containsExactly(3, 3, 1);
        assertThat(seen).containsExactlyElementsOf(expected);
    }

    @Test
    void aRowIngestedBetweenPagesNeitherRepeatsNorShiftsARow() throws Exception {
        UUID customer = UUID.randomUUID();
        UUID oldest = insert(customer, at(1));
        UUID second = insert(customer, at(2));
        UUID third = insert(customer, at(3));
        UUID newest = insert(customer, at(4));
        String token = TOKENS.forCustomer(customer);

        JsonNode first = json(api.get("/transactions?limit=2", bearer(token)));
        insert(customer, at(10));
        JsonNode next = json(api.get(
                "/transactions?limit=2&cursor=" + first.get("nextCursor").asString(), bearer(token)));

        assertThat(ids(first)).containsExactly(newest, third);
        assertThat(ids(next)).containsExactly(second, oldest);
        assertThat(next.get("nextCursor").isNull()).isTrue();
    }

    @Test
    void cursorKeepsMicrosecondsSoRowsAMicrosecondApartAreAllReturned() throws Exception {
        UUID customer = UUID.randomUUID();
        Instant base = Instant.parse("2026-11-10T08:00:00.123456Z");
        List<UUID> newestFirst = new ArrayList<>();
        for (int micro = 0; micro < 4; micro++) {
            newestFirst.addFirst(insert(customer, base.plusNanos(micro * 1_000L)));
        }
        String token = TOKENS.forCustomer(customer);

        JsonNode first = json(api.get("/transactions?limit=1", bearer(token)));
        List<UUID> seen = new ArrayList<>(ids(first));
        String cursor = first.get("nextCursor").asString();
        while (cursor != null) {
            JsonNode page = json(api.get("/transactions?limit=1&cursor=" + cursor, bearer(token)));
            seen.addAll(ids(page));
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asString();
        }

        assertThat(seen).containsExactlyElementsOf(newestFirst);
    }

    @Test
    void withoutALimitAPageHoldsFiftyAndTheMostIsTwoHundred() throws Exception {
        UUID customer = UUID.randomUUID();
        StringBuilder values = new StringBuilder();
        for (int i = 0; i < 201; i++) {
            values.append(i == 0 ? "" : ", ").append(values(UUID.randomUUID(), customer, at(0).plusSeconds(i)));
        }
        DATABASE.asAdmin("insert into query.read_transaction (" + COLUMNS + ") values " + values);
        String token = TOKENS.forCustomer(customer);

        JsonNode byDefault = json(api.get("/transactions", bearer(token)));
        JsonNode most = json(api.get("/transactions?limit=200", bearer(token)));

        assertThat(byDefault.get("items").size()).isEqualTo(50);
        assertThat(byDefault.get("nextCursor").isNull()).isFalse();
        assertThat(most.get("items").size()).isEqualTo(200);
        assertThat(most.get("nextCursor").isNull()).isFalse();
    }

    // --- Fields --------------------------------------------------------------------------------

    @Test
    void showsEveryFieldInCamelCaseWithTheJohannesburgOffsetAndNullsWritten() throws Exception {
        UUID customer = UUID.randomUUID();
        UUID id = insert(customer, Instant.parse("2026-11-16T23:30:00Z"), new BigDecimal("150.0000"));

        JsonNode item = json(api.get("/transactions", bearer(TOKENS.forCustomer(customer)))).get("items").get(0);

        assertThat(fieldNames(item)).containsExactly("id", "source", "amount", "currency", "direction",
                "transactedAt", "description", "maskedCardRef", "categorisationStatus", "category", "group");
        assertThat(item.get("id").asString()).isEqualTo(id.toString());
        assertThat(item.get("source").asString()).isEqualTo("CARD");
        assertThat(item.get("amount").isString()).as("amount is a decimal string").isTrue();
        assertThat(item.get("amount").asString()).isEqualTo("150.00");
        assertThat(item.get("currency").asString()).isEqualTo("ZAR");
        assertThat(item.get("direction").asString()).isEqualTo("DEBIT");
        assertThat(item.get("transactedAt").asString()).isEqualTo("2026-11-17T01:30:00+02:00");
        assertThat(item.get("description").asString()).isEqualTo("Synthetic purchase");
        assertThat(item.get("maskedCardRef").asString()).isEqualTo("****1234");
        assertThat(item.get("categorisationStatus").asString()).isEqualTo("PENDING");
        assertThat(item.get("category").isNull()).isTrue();
        assertThat(item.get("group").isNull()).isTrue();
    }

    // --- Categories (Story 3.4) ----------------------------------------------------------------

    @Test
    void aCategorisedTransactionShowsItsCategoryAndGroupWithNamesAndAPendingOneShowsNeither() throws Exception {
        UUID customer = UUID.randomUUID();
        UUID rent = insertCategorised(customer, at(3), "RENT_AND_PREMISES");
        UUID unmatched = insertCategorised(customer, at(2), "UNCATEGORISED");
        UUID pending = insert(customer, at(1));

        JsonNode page = json(api.get("/transactions", bearer(TOKENS.forCustomer(customer))));
        JsonNode items = page.get("items");

        assertThat(ids(page)).containsExactly(rent, unmatched, pending);
        assertCategory(items.get(0), "CATEGORISED", "RENT_AND_PREMISES", "Rent & premises", "OPERATING", "Operating");
        assertCategory(items.get(1), "CATEGORISED", "UNCATEGORISED", "Uncategorised", "UNCATEGORISED",
                "Uncategorised");
        assertThat(items.get(2).get("categorisationStatus").asString()).isEqualTo("PENDING");
        assertThat(items.get(2).get("category").isNull()).as("awaiting categorisation is never UNCATEGORISED")
                .isTrue();
        assertThat(items.get(2).get("group").isNull()).isTrue();
    }

    private static void assertCategory(
            JsonNode item, String status, String code, String name, String groupCode, String groupName) {
        assertThat(item.get("categorisationStatus").asString()).isEqualTo(status);
        assertThat(item.get("category").get("code").asString()).isEqualTo(code);
        assertThat(item.get("category").get("name").asString()).isEqualTo(name);
        assertThat(item.get("group").get("code").asString()).isEqualTo(groupCode);
        assertThat(item.get("group").get("name").asString()).isEqualTo(groupName);
    }

    @Test
    void anEmptyListIsAnEmptyPageWithoutCursor() throws Exception {
        HttpResponse<String> response = api.get("/transactions", bearer(TOKENS.forCustomer(UUID.randomUUID())));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/json"));
        assertThat(json(response)).hasToString("{\"items\":[],\"nextCursor\":null}");
    }

    // --- Authentication and authorisation ------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"/transactions", "/nope", "/v3", "/actuator/health/liveness/x"})
    void withoutATokenEveryProtectedPathIsUnauthenticated(String path) throws Exception {
        HttpResponse<String> response = api.get(path);

        if (path.startsWith("/actuator")) {
            // Hidden Actuator paths are not found before security runs.
            assertProblem(response, 404, "not-found");
        } else {
            assertProblem(response, 401, "unauthenticated");
            assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
        }
    }

    @Test
    void anExpiredTokenIsUnauthenticated() throws Exception {
        String token = TOKENS.forCustomer(UUID.randomUUID(), claims -> claims
                .issueTime(java.util.Date.from(Instant.now().minus(Duration.ofHours(2))))
                .expirationTime(java.util.Date.from(Instant.now().minus(Duration.ofHours(1)))));

        assertProblem(api.get("/transactions", bearer(token)), 401, "unauthenticated");
    }

    @Test
    void aTokenForAnotherAudienceIsUnauthenticated() throws Exception {
        String token = TOKENS.forCustomer(UUID.randomUUID(), claims -> claims.audience("account"));

        assertProblem(api.get("/transactions", bearer(token)), 401, "unauthenticated");
    }

    @Test
    void aTokenFromAnotherIssuerIsUnauthenticated() throws Exception {
        String token = TOKENS.forCustomer(UUID.randomUUID(),
                claims -> claims.issuer("https://elsewhere.example.invalid/realms/txagg"));

        assertProblem(api.get("/transactions", bearer(token)), 401, "unauthenticated");
    }

    @Test
    void aTokenWithABadSignatureIsUnauthenticated() throws Exception {
        assertProblem(api.get("/transactions", bearer(TOKENS.badSignature(UUID.randomUUID()))),
                401, "unauthenticated");
    }

    @Test
    void aMalformedBearerValueIsUnauthenticatedAndNotRepeated() throws Exception {
        HttpResponse<String> response = api.get("/transactions", "Authorization", "Bearer not-a-token");

        assertProblem(response, 401, "unauthenticated");
        assertThat(response.body()).doesNotContain("not-a-token");
    }

    @Test
    void aTokenWithoutCustomerIdIsForbidden() throws Exception {
        assertProblem(api.get("/transactions", bearer(TOKENS.withoutCustomer())), 403, "forbidden");
    }

    static Stream<Object> notUuidClaims() {
        return Stream.of("customer-a", "1-1-1-1-1", 12345, UUID.randomUUID().toString().toUpperCase(Locale.ROOT));
    }

    @ParameterizedTest
    @MethodSource("notUuidClaims")
    void aTokenWhoseCustomerIdIsNotAUuidIsForbidden(Object claim) throws Exception {
        String token = TOKENS.forCustomer(UUID.randomUUID(), claims -> claims.claim("customer_id", claim));

        HttpResponse<String> response = api.get("/transactions", bearer(token));

        assertProblem(response, 403, "forbidden");
        assertThat(response.body()).doesNotContain(String.valueOf(claim));
    }

    @Test
    void aKeySetOutOfReachIsServiceUnavailableNotAFailure() throws Exception {
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.put("txagg.auth.issuer-uri", TestTokens.ISSUER);
        properties.put("txagg.auth.jwk-set-uri", TestTokens.UNUSED_JWK_SET_URI);
        try (ApiContext unreachable = ApiContext.start(properties)) {
            assertProblem(unreachable.get("/transactions", bearer(TOKENS.forCustomer(UUID.randomUUID()))),
                    503, "service-unavailable");
        }
    }

    // --- Versioning ----------------------------------------------------------------------------

    @Test
    void noVersionHeaderIsVersionOneAndVersionOneGivesTheSameBody() throws Exception {
        UUID customer = UUID.randomUUID();
        insert(customer, at(1));
        insert(customer, at(2));
        String token = TOKENS.forCustomer(customer);

        HttpResponse<String> without = api.get("/transactions", bearer(token));
        HttpResponse<String> versionOne = api.get("/transactions", "Authorization", "Bearer " + token, "API-Version", "1");

        assertThat(without.statusCode()).isEqualTo(200);
        assertThat(versionOne.statusCode()).isEqualTo(200);
        assertThat(json(versionOne)).isEqualTo(json(without));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2", "abc"})
    void anUnsupportedVersionIsRefusedWithoutRepeatingIt(String version) throws Exception {
        HttpResponse<String> response = api.get("/transactions",
                "Authorization", "Bearer " + TOKENS.forCustomer(UUID.randomUUID()), "API-Version", version);

        assertProblem(response, 400, "unsupported-api-version");
        assertThat(problem(response).get("detail").asString()).doesNotContain(version);
        assertThat(problem(response).get("title").asString()).doesNotContain(version);
    }

    // --- Parameters and other errors -----------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"limit=0", "limit=201", "limit=x", "limit=-1", "cursor=%25%25%25",
        "cursor=anVuaw", "cursor=", "cursor=MjAyNi0xMS0xMFQwODowMDowMFp8MS0xLTEtMS0x"})
    void aBadParameterIsAnInvalidParameterProblemThatDoesNotRepeatTheValue(String query) throws Exception {
        String value = java.net.URLDecoder.decode(query.substring(query.indexOf('=') + 1), StandardCharsets.UTF_8);

        HttpResponse<String> response =
                api.get("/transactions?" + query, bearer(TOKENS.forCustomer(UUID.randomUUID())));

        assertProblem(response, 400, "invalid-parameter");
        if (!value.isEmpty()) {
            assertThat(problem(response).get("detail").asString()).doesNotContain(value);
        }
    }

    @Test
    void aCursorOfJunkThatIsValidBase64IsInvalid() throws Exception {
        String junk = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("junk|junk".getBytes(StandardCharsets.UTF_8));

        assertProblem(api.get("/transactions?cursor=" + junk, bearer(TOKENS.forCustomer(UUID.randomUUID()))),
                400, "invalid-parameter");
    }

    @Test
    void anUnknownPathWithATokenIsNotFound() throws Exception {
        HttpResponse<String> response = api.get("/nope", bearer(TOKENS.forCustomer(UUID.randomUUID())));

        assertProblem(response, 404, "not-found");
        assertThat(problem(response).get("detail").asString()).doesNotContain("nope");
    }

    @ParameterizedTest
    // An encoded slash never reaches the application: Tomcat refuses it with its own page.
    @ValueSource(strings = {"/transactions;x=1", "/transactions/%2e%2e/transactions"})
    void aPathTheFirewallRejectsIsABadRequestProblem(String path) throws Exception {
        assertProblem(api.get(path, bearer(TOKENS.forCustomer(UUID.randomUUID()))), 400, "bad-request");
    }

    @Test
    void anotherMethodIsNotAllowed() throws Exception {
        HttpResponse<String> response = api.send(
                HttpRequest.newBuilder(api.uri("/transactions")).DELETE(),
                "Authorization", "Bearer " + TOKENS.forCustomer(UUID.randomUUID()));

        assertProblem(response, 405, "method-not-allowed");
    }

    @Test
    void anUnservableMediaTypeIsNotAcceptable() throws Exception {
        HttpResponse<String> response = api.get("/transactions",
                "Authorization", "Bearer " + TOKENS.forCustomer(UUID.randomUUID()), "Accept", "application/xml");

        assertProblem(response, 406, "not-acceptable");
    }

    @Test
    void aHiddenActuatorPathIsANotFoundProblemWithOrWithoutAToken() throws Exception {
        assertProblem(api.get("/actuator/health"), 404, "not-found");
        assertProblem(api.get("/actuator/health", bearer(TOKENS.forCustomer(UUID.randomUUID()))), 404, "not-found");
    }

    // --- The committed description ------------------------------------------------------------

    @Test
    void aPageAndAProblemConformToTheCommittedDescription() throws Exception {
        OpenApiInteractionValidator validator = OpenApiInteractionValidator
                .createForInlineApiSpecification(Files.readString(ComposeFile.path(OpenApiDocumentIT.COMMITTED)))
                .build();
        UUID customer = UUID.randomUUID();
        insert(customer, at(1));
        insertCategorised(customer, at(2), "TRANSFERS");
        insert(customer, at(3));

        HttpResponse<String> page = api.get("/transactions?limit=2", bearer(TOKENS.forCustomer(customer)));
        HttpResponse<String> problem = api.get("/transactions?limit=0", bearer(TOKENS.forCustomer(customer)));
        HttpResponse<String> unauthenticated = api.get("/transactions");

        assertThat(page.statusCode()).isEqualTo(200);
        for (HttpResponse<String> response : List.of(page, problem, unauthenticated)) {
            assertThat(conformance(validator, response.statusCode(), contentType(response), response.body())
                            .getMessages())
                    .as(response.body())
                    .isEmpty();
        }
        // The validator does check: an amount as a number does not conform.
        String numericAmount = page.body().replaceFirst("\"amount\":\"([0-9.]+)\"", "\"amount\":$1");
        assertThat(conformance(validator, 200, contentType(page), numericAmount).hasErrors()).isTrue();
    }

    private static String contentType(HttpResponse<String> response) {
        return response.headers().firstValue("Content-Type").orElseThrow();
    }

    private static ValidationReport conformance(
            OpenApiInteractionValidator validator, int status, String contentType, String body) {
        return validator.validateResponse("/transactions", Request.Method.GET,
                SimpleResponse.Builder.status(status).withContentType(contentType).withBody(body).build());
    }

    // --- Public paths --------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/health/liveness", "/v3/api-docs", "/v3/api-docs/swagger-config",
        "/swagger-ui.html", "/swagger-ui/index.html"})
    void probesTheApiDescriptionAndSwaggerUiNeedNoToken(String path) throws Exception {
        assertThat(api.get(path).statusCode()).as(path).isEqualTo(200);
    }

    // --- Helpers -------------------------------------------------------------------------------

    private record Row(UUID id, Instant transactedAt) {}

    private static final String COLUMNS = "transaction_id, customer_id, source, source_txn_id, amount, currency,"
            + " direction, transacted_at, business_date, description, mcc, masked_card_ref, category_code,"
            + " categorisation_status, ruleset_version";

    private static Instant at(int minute) {
        return Instant.parse(BASE).plus(Duration.ofMinutes(minute));
    }

    private static UUID insert(UUID customer, Instant transactedAt) throws Exception {
        return insert(customer, transactedAt, new BigDecimal("12.3400"));
    }

    /** A pending card row, inserted as the superuser: the API reads what the projection wrote. */
    private static UUID insert(UUID customer, Instant transactedAt, BigDecimal amount) throws Exception {
        UUID id = UUID.randomUUID();
        DATABASE.asAdmin("insert into query.read_transaction (" + COLUMNS + ") values "
                + values(id, customer, transactedAt, amount));
        return id;
    }

    /** A card row categorised by rule set 1, inserted as the superuser. */
    private static UUID insertCategorised(UUID customer, Instant transactedAt, String categoryCode) throws Exception {
        UUID id = insert(customer, transactedAt);
        DATABASE.asAdmin("update query.read_transaction set category_code = '" + categoryCode
                + "', categorisation_status = 'CATEGORISED', ruleset_version = 1 where transaction_id = '" + id + "'");
        return id;
    }

    private static String values(UUID id, UUID customer, Instant transactedAt) {
        return values(id, customer, transactedAt, new BigDecimal("12.3400"));
    }

    private static String values(UUID id, UUID customer, Instant transactedAt, BigDecimal amount) {
        // business_date is not read by the list; any date satisfies the column.
        return "('" + id + "', '" + customer + "', 'CARD', 'C-" + id + "', " + amount.toPlainString()
                + ", 'ZAR', 'DEBIT', '" + transactedAt + "', '2026-11-10', 'Synthetic purchase', '5411',"
                + " '****1234', null, 'PENDING', null)";
    }

    private static String[] bearer(String token) {
        return new String[] {"Authorization", "Bearer " + token};
    }

    private static JsonNode json(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JsonMapper.shared().readTree(response.body());
    }

    private static JsonNode problem(HttpResponse<String> response) {
        return JsonMapper.shared().readTree(response.body());
    }

    private static List<UUID> ids(JsonNode page) {
        List<UUID> ids = new ArrayList<>();
        page.get("items").forEach(item -> ids.add(UUID.fromString(item.get("id").asString())));
        return ids;
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.propertyNames().forEach(names::add);
        return names;
    }

    private static void assertProblem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith(PROBLEM_JSON));
        JsonNode problem = JsonMapper.shared().readTree(response.body());
        assertThat(problem.get("type").asString()).isEqualTo("urn:txagg:problem:" + code);
        assertThat(problem.get("status").asInt()).isEqualTo(status);
        assertThat(problem.get("title").asString()).isNotBlank();
        assertThat(problem.get("detail").asString()).isNotBlank();
    }
}
