package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The realm file read as data, with no Keycloak (RealmIT imports it): its users are the fixture's
 * customers, its client and mappers are those AD-10 names, and no password is written in it.
 */
class RealmFileTest {

    private static final JsonNode REALM = read();

    private static JsonNode read() {
        return JsonMapper.shared().readTree(ComposeFile.realmFile().toFile());
    }

    @Test
    void isTheTxaggRealm() {
        assertThat(REALM.get("realm").asString()).isEqualTo("txagg");
        assertThat(REALM.get("enabled").asBoolean()).isTrue();
    }

    @Test
    void hasOneSyntheticUserPerFixtureCustomerCarryingItsId() throws Exception {
        List<String> fixture = new ArrayList<>();
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("fixtures/demo-customers.json")) {
            assertThat(in).isNotNull();
            JsonMapper.shared().readTree(in).get("customers")
                    .forEach(customer -> fixture.add(customer.get("customerId").asString()));
        }
        List<String> users = new ArrayList<>();
        for (JsonNode user : REALM.get("users")) {
            assertThat(user.get("attributes").get("customer_id").size()).isOne();
            users.add(user.get("attributes").get("customer_id").get(0).asString());
            assertThat(user.get("email").asString()).endsWith("@example.invalid");
            assertThat(user.get("enabled").asBoolean()).isTrue();
        }

        assertThat(users).containsExactlyInAnyOrderElementsOf(fixture);
    }

    @Test
    void noPasswordIsWrittenOnlyAnEnvironmentReference() throws Exception {
        for (JsonNode user : REALM.get("users")) {
            for (JsonNode credential : user.get("credentials")) {
                assertThat(credential.get("value").asString()).isEqualTo("${KEYCLOAK_DEMO_PASSWORD}");
                assertThat(credential.get("temporary").asBoolean()).isFalse();
            }
        }
        String text = Files.readString(ComposeFile.realmFile());
        assertThat(text).doesNotContain("\"secret\"", "privateKey", "\"hashedSaltedValue\"", "localonly");
    }

    @Test
    void publicClientWithDirectGrantsOnlyAddsTheAudienceAndTheCustomerIdClaim() {
        JsonNode client = only(REALM.get("clients"), "clientId", "txagg-cli");
        assertThat(client.get("publicClient").asBoolean()).isTrue();
        assertThat(client.get("directAccessGrantsEnabled").asBoolean()).isTrue();
        assertThat(client.get("standardFlowEnabled").asBoolean()).isFalse();

        JsonNode audience = only(client.get("protocolMappers"), "protocolMapper", "oidc-audience-mapper");
        assertThat(audience.at("/config/included.custom.audience").asString()).isEqualTo("txagg-api");
        assertThat(audience.at("/config/access.token.claim").asString()).isEqualTo("true");

        JsonNode customer = only(client.get("protocolMappers"), "protocolMapper", "oidc-usermodel-attribute-mapper");
        assertThat(customer.at("/config/user.attribute").asString()).isEqualTo("customer_id");
        assertThat(customer.at("/config/claim.name").asString()).isEqualTo("customer_id");
        assertThat(customer.at("/config/access.token.claim").asString()).isEqualTo("true");
    }

    @Test
    void userProfileKeepsUnmanagedAttributes() {
        JsonNode provider = REALM.at("/components/org.keycloak.userprofile.UserProfileProvider/0");
        assertThat(provider.get("providerId").asString()).isEqualTo("declarative-user-profile");
        JsonNode config = JsonMapper.shared().readTree(provider.at("/config/kc.user.profile.config/0").asString());

        assertThat(config.get("unmanagedAttributePolicy").asString()).isEqualTo("ENABLED");
    }

    @Test
    void customerIdIsAManagedAttributeOnlyAdministratorsSeeOrEdit() {
        JsonNode provider = REALM.at("/components/org.keycloak.userprofile.UserProfileProvider/0");
        JsonNode config = JsonMapper.shared().readTree(provider.at("/config/kc.user.profile.config/0").asString());

        JsonNode customerId = only(config.get("attributes"), "name", "customer_id");
        assertThat(customerId.at("/permissions/edit").toString()).isEqualTo("[\"admin\"]");
        assertThat(customerId.at("/permissions/view").toString()).isEqualTo("[\"admin\"]");
    }

    @Test
    void clientGetsOnlyTheBasicScopeSoTokensCarryNoEmailNorName() {
        JsonNode client = only(REALM.get("clients"), "clientId", "txagg-cli");

        assertThat(client.get("defaultClientScopes").toString()).isEqualTo("[\"basic\"]");
        assertThat(client.get("optionalClientScopes").isEmpty()).isTrue();
    }

    private static JsonNode only(JsonNode array, String field, String value) {
        List<JsonNode> matches = array.valueStream().filter(node -> node.get(field).asString().equals(value)).toList();
        assertThat(matches).as("%s = %s", field, value).hasSize(1);
        return matches.getFirst();
    }
}
