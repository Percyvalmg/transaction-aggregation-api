package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The realm file of {@code infra/keycloak} imported by Keycloak on the compose image: every demo
 * user gets, by password grant on the public client, a token whose audience holds {@code txagg-api}
 * and whose {@code customer_id} is its fixture id, and {@code query-api} accepts that token.
 */
class RealmIT {

    private static final String REALM = "txagg";
    private static final String CLIENT = "txagg-cli";
    // Generated per run: the realm file reads it from the environment, as compose passes it.
    private static final String DEMO_PASSWORD = UUID.randomUUID().toString();
    private static final String ADMIN_PASSWORD = UUID.randomUUID().toString();

    @SuppressWarnings("resource")
    private static final GenericContainer<?> KEYCLOAK = new GenericContainer<>(ComposeFile.image("keycloak"))
            .withCommand("start-dev", "--import-realm")
            .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", "admin")
            .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", ADMIN_PASSWORD)
            .withEnv("KEYCLOAK_DEMO_PASSWORD", DEMO_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(ComposeFile.realmFile()),
                    "/opt/keycloak/data/import/txagg-realm.json")
            .withExposedPorts(8080)
            .waitingFor(Wait.forHttp("/realms/" + REALM).forPort(8080).withStartupTimeout(Duration.ofMinutes(3)));

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private static ApiContext api;

    @BeforeAll
    static void start() {
        KEYCLOAK.start();
        // Without KC_HOSTNAME the issuer is the address the token was requested at: this one.
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.put("txagg.auth.issuer-uri", realmUrl());
        properties.put("txagg.auth.jwk-set-uri", realmUrl() + "/protocol/openid-connect/certs");
        api = ApiContext.start(properties);
    }

    @AfterAll
    static void stop() {
        if (api != null) {
            api.close();
        }
        KEYCLOAK.stop();
    }

    @Test
    void everyDemoUserGetsATokenForTheApiCarryingItsFixtureCustomerId() throws Exception {
        List<String> fixtureIds = fixtureCustomerIds();
        List<String> tokenIds = new ArrayList<>();
        for (String username : usernames()) {
            JsonNode claims = claims(token(username));

            assertThat(audiences(claims)).as("aud of %s", username).contains("txagg-api");
            assertThat(claims.get("iss").asString()).isEqualTo(realmUrl());
            tokenIds.add(claims.get("customer_id").asString());
        }

        assertThat(tokenIds).containsExactlyInAnyOrderElementsOf(fixtureIds);
    }

    @Test
    void accessTokensCarryNoEmailNorName() throws Exception {
        JsonNode claims = claims(token(usernames().getFirst()));

        assertThat(claims.has("sub")).isTrue();
        assertThat(claims.has("email")).isFalse();
        assertThat(claims.has("name")).isFalse();
        assertThat(claims.has("given_name")).isFalse();
        assertThat(claims.has("family_name")).isFalse();
        assertThat(claims.has("preferred_username")).isFalse();
    }

    @Test
    void aUserCannotChangeTheirOwnCustomerId() throws Exception {
        String username = usernames().getFirst();
        String token = token(username);
        String own = claims(token).get("customer_id").asString();
        String other = fixtureCustomerIds().stream().filter(id -> !id.equals(own)).findFirst().orElseThrow();
        String update = "{\"username\":\"" + username + "\",\"attributes\":{\"customer_id\":[\"" + other + "\"]}}";

        HttpResponse<String> attempt = HTTP.send(HttpRequest.newBuilder(URI.create(realmUrl() + "/account/"))
                        .timeout(Duration.ofSeconds(15))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(update))
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(attempt.statusCode()).as(attempt.body()).isGreaterThanOrEqualTo(400);
        String admin = adminToken();
        JsonNode user = adminGet(admin, "/users?exact=true&username=" + username).get(0);
        assertThat(user.at("/attributes/customer_id/0").asString()).isEqualTo(own);
        assertThat(claims(token(username)).get("customer_id").asString()).isEqualTo(own);
        // Declared in the user profile, viewable and editable by administrators only.
        JsonNode attribute = adminGet(admin, "/users/profile").get("attributes").valueStream()
                .filter(declared -> declared.get("name").asString().equals("customer_id"))
                .findFirst()
                .orElseThrow();
        assertThat(attribute.at("/permissions/edit").toString()).isEqualTo("[\"admin\"]");
        assertThat(attribute.at("/permissions/view").toString()).isEqualTo("[\"admin\"]");
    }

    @Test
    void queryApiAcceptsARealmTokenAndListsThatCustomersRows() throws Exception {
        String username = usernames().getFirst();
        String token = token(username);
        String customer = claims(token).get("customer_id").asString();
        UUID id = UUID.randomUUID();
        DATABASE.asAdmin("insert into query.read_transaction (transaction_id, customer_id, source, source_txn_id,"
                + " amount, currency, direction, transacted_at, business_date, description, categorisation_status)"
                + " values ('" + id + "', '" + customer + "', 'CARD', 'C-1', 10.0000, 'ZAR', 'DEBIT',"
                + " '2026-11-16T10:00:00Z', '2026-11-16', 'Synthetic purchase', 'PENDING')");

        HttpResponse<String> response = api.get("/transactions", "Authorization", "Bearer " + token);

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        JsonNode items = JsonMapper.shared().readTree(response.body()).get("items");
        assertThat(items.size()).isOne();
        assertThat(items.get(0).get("id").asString()).isEqualTo(id.toString());
        assertThat(items.get(0).get("categorisationStatus").asString()).isEqualTo("PENDING");
    }

    @Test
    void aWrongPasswordGetsNoToken() throws Exception {
        HttpResponse<String> response = tokenResponse(usernames().getFirst(), "wrong-" + DEMO_PASSWORD);

        // Keycloak answers invalid_grant, as 400 or 401 depending on the version.
        assertThat(response.statusCode()).isIn(400, 401);
        assertThat(response.body()).doesNotContain("access_token");
    }

    private static String adminToken() throws Exception {
        String form = "grant_type=password&client_id=admin-cli&username=admin&password="
                + URLEncoder.encode(ADMIN_PASSWORD, StandardCharsets.UTF_8);
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(baseUrl()
                                + "/realms/master/protocol/openid-connect/token"))
                        .timeout(Duration.ofSeconds(15))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JsonMapper.shared().readTree(response.body()).get("access_token").asString();
    }

    private static JsonNode adminGet(String adminToken, String path) throws Exception {
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(
                                baseUrl() + "/admin/realms/" + REALM + path))
                        .timeout(Duration.ofSeconds(15))
                        .header("Authorization", "Bearer " + adminToken)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JsonMapper.shared().readTree(response.body());
    }

    private static String baseUrl() {
        return "http://" + KEYCLOAK.getHost() + ":" + KEYCLOAK.getMappedPort(8080);
    }

    private static String realmUrl() {
        return "http://" + KEYCLOAK.getHost() + ":" + KEYCLOAK.getMappedPort(8080) + "/realms/" + REALM;
    }

    private static List<String> usernames() throws Exception {
        List<String> names = new ArrayList<>();
        JsonMapper.shared().readTree(ComposeFile.realmFile().toFile()).get("users")
                .forEach(user -> names.add(user.get("username").asString()));
        return names;
    }

    private static List<String> fixtureCustomerIds() throws Exception {
        try (InputStream in = RealmIT.class.getClassLoader().getResourceAsStream("fixtures/demo-customers.json")) {
            assertThat(in).as("demo customer fixture from contracts").isNotNull();
            List<String> ids = new ArrayList<>();
            JsonMapper.shared().readTree(in).get("customers")
                    .forEach(customer -> ids.add(customer.get("customerId").asString()));
            return ids;
        }
    }

    private static String token(String username) throws Exception {
        HttpResponse<String> response = tokenResponse(username, DEMO_PASSWORD);
        assertThat(response.statusCode()).as("token for %s: %s", username, response.body()).isEqualTo(200);
        return JsonMapper.shared().readTree(response.body()).get("access_token").asString();
    }

    private static HttpResponse<String> tokenResponse(String username, String password) throws Exception {
        String form = "grant_type=password&client_id=" + CLIENT
                + "&username=" + URLEncoder.encode(username, StandardCharsets.UTF_8)
                + "&password=" + URLEncoder.encode(password, StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(URI.create(realmUrl() + "/protocol/openid-connect/token"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode claims(String token) {
        String payload = token.split("\\.")[1];
        return JsonMapper.shared().readTree(Base64.getUrlDecoder().decode(payload));
    }

    private static List<String> audiences(JsonNode claims) {
        JsonNode aud = claims.get("aud");
        List<String> audiences = new ArrayList<>();
        if (aud.isArray()) {
            aud.forEach(value -> audiences.add(value.asString()));
        } else {
            audiences.add(aud.asString());
        }
        return audiences;
    }
}
