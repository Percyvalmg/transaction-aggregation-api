package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.fail;

import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keycloak through its host address, as a reviewer reaches it. A failed call reports its status
 * only: neither the password sent nor a token received appears in a message.
 */
final class Keycloak {

    static final String REALM = "txagg";
    static final String CLIENT = "txagg-cli";

    private Keycloak() {}

    /** An access token for a demo user, by the password grant of the public demo client. */
    static String userToken(String username) {
        return passwordGrant(REALM, CLIENT, username, Stack.required("KEYCLOAK_DEMO_PASSWORD"));
    }

    /** The issuer every token of the realm names: the host address (AD-10). */
    static String issuer() {
        return Stack.keycloak() + "/realms/" + REALM;
    }

    /** The claims of a token, read without checking its signature (query-api checks that). */
    static JsonNode claims(String token) {
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            fail("the access token is not a JWS in compact form");
        }
        return JsonMapper.shared().readTree(Base64.getUrlDecoder().decode(parts[1]));
    }

    /** Each realm user's {@code customer_id} attribute, by username; null for a user without one. */
    static Map<String, String> realmCustomerIds() {
        HttpResponse<String> response = Stack.get(users() + "?briefRepresentation=false&max=1000", admin());
        if (response.statusCode() != 200) {
            fail("Keycloak admin API listed the users of realm %s with status %d", REALM, response.statusCode());
        }
        Map<String, String> ids = new TreeMap<>();
        for (JsonNode user : Stack.json(response)) {
            JsonNode values = user.path("attributes").path("customer_id");
            ids.put(user.path("username").asString(), values.isArray() && values.size() == 1
                    ? values.get(0).asString()
                    : null);
        }
        return ids;
    }

    /**
     * A token of the realm's built-in {@code admin-cli} client for a demo user: signed by the realm
     * and naming its issuer, but for the admin API's audience and without {@code customer_id}.
     */
    static String otherAudienceToken(String username) {
        return passwordGrant(REALM, "admin-cli", username, Stack.required("KEYCLOAK_DEMO_PASSWORD"));
    }

    /**
     * Adds a realm user without a {@code customer_id} attribute, with the demo password, and returns
     * a {@code txagg-cli} token for it. {@link #deleteUser} must remove it again: the realm's users
     * are otherwise exactly the demo customers.
     */
    static String userWithoutCustomerIdToken(String username) {
        deleteUser(username);
        Map<String, Object> user = Map.of(
                "username", username,
                "enabled", true,
                "emailVerified", true,
                "email", username + "@example.invalid",
                "firstName", "E2e",
                "lastName", "Test",
                "credentials", List.of(Map.of(
                        "type", "password", "temporary", false, "value", Stack.required("KEYCLOAK_DEMO_PASSWORD"))));
        int created = Stack.postJson(users(), JsonMapper.shared().writeValueAsString(user), admin()).statusCode();
        if (created != 201) {
            fail("Keycloak admin API created user %s with status %d", username, created);
        }
        return userToken(username);
    }

    /** Removes the realm user {@code username}, if there is one. */
    static void deleteUser(String username) {
        HttpResponse<String> found = Stack.get(
                users() + "?exact=true&username=" + URLEncoder.encode(username, StandardCharsets.UTF_8), admin());
        if (found.statusCode() != 200) {
            fail("Keycloak admin API looked up user %s with status %d", username, found.statusCode());
        }
        for (JsonNode user : Stack.json(found)) {
            int deleted = Stack.delete(users() + "/" + user.path("id").asString(), admin()).statusCode();
            if (deleted != 204) {
                fail("Keycloak admin API deleted user %s with status %d", username, deleted);
            }
        }
    }

    private static String users() {
        return Stack.keycloak() + "/admin/realms/" + REALM + "/users";
    }

    /** The headers of an admin API call, with a token of the master realm's admin. */
    private static Map<String, String> admin() {
        String token = passwordGrant("master", "admin-cli", "admin", Stack.required("KEYCLOAK_ADMIN_PASSWORD"));
        return Map.of("Authorization", "Bearer " + token, "Accept", "application/json");
    }

    private static String passwordGrant(String realm, String client, String username, String password) {
        return passwordGrant(Stack.keycloak(), realm, client, username, password);
    }

    /** The password grant against Keycloak at {@code baseUrl}; package-private for its unit test. */
    static String passwordGrant(String baseUrl, String realm, String client, String username, String password) {
        HttpResponse<String> response = Stack.postForm(
                baseUrl + "/realms/" + URLEncoder.encode(realm, StandardCharsets.UTF_8)
                        + "/protocol/openid-connect/token",
                Map.of("grant_type", "password", "client_id", client, "username", username, "password", password));
        if (response.statusCode() != 200) {
            fail("token request for %s in realm %s answered %d", username, realm, response.statusCode());
        }
        String token = Stack.json(response).path("access_token").asString("");
        if (token.isEmpty()) {
            fail("token response for %s in realm %s holds no access_token", username, realm);
        }
        return token;
    }
}
