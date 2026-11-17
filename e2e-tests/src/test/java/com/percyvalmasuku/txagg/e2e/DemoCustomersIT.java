package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The demo customer ids agree everywhere they are held: the {@code contracts} fixture, the realm
 * users' {@code customer_id} attributes, the ingestion customer registry and the mock's data.
 */
class DemoCustomersIT {

    @Test
    void fixtureRealmRegistryAndMockHoldExactlyTheSameCustomerIds() {
        Set<String> fixture = DemoFixture.customerIds();
        assertThat(fixture).as("fixture customer ids").isNotEmpty();

        Map<String, Set<String>> sources = new LinkedHashMap<>();
        sources.put("realm users' customer_id", realmIds());
        sources.put("ingestion.customer_registry", registryIds());
        sources.put("mock-sources /admin/customers", mockIds());

        assertThat(IdSets.differences("the contracts fixture", fixture, sources))
                .as("customer ids that differ from the fixture")
                .isEmpty();
    }

    private static Set<String> realmIds() {
        Map<String, String> byUser = Keycloak.realmCustomerIds();
        assertThat(byUser.entrySet())
                .as("realm users without exactly one customer_id")
                .allSatisfy(entry -> assertThat(entry.getValue()).as(entry.getKey()).isNotBlank());
        return lowerCase(byUser.values());
    }

    /** Read-only, as the PostgreSQL superuser inside its container: no port is published. */
    private static Set<String> registryIds() {
        List<String> rows = Stack.compose(
                "exec", "-T", "-e", "PGOPTIONS=-c default_transaction_read_only=on", "postgres",
                "psql", "--username", "txagg_admin", "--dbname", "txagg",
                "--no-psqlrc", "--tuples-only", "--no-align", "--set", "ON_ERROR_STOP=1",
                "--command", "select customer_id from ingestion.customer_registry");
        return lowerCase(rows);
    }

    private static Set<String> mockIds() {
        HttpResponse<String> response = Stack.get(Stack.mockSources() + "/admin/customers");
        assertThat(response.statusCode()).as("GET /admin/customers").isEqualTo(200);
        Set<String> ids = new TreeSet<>();
        for (JsonNode id : Stack.json(response).path("customers")) {
            ids.add(id.asString().toLowerCase());
        }
        return ids;
    }

    private static Set<String> lowerCase(Iterable<String> values) {
        Set<String> ids = new TreeSet<>();
        values.forEach(value -> ids.add(value.toLowerCase()));
        return ids;
    }
}
