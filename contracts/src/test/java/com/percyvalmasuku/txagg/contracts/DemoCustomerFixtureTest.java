package com.percyvalmasuku.txagg.contracts;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The fixture is the single definition of the three demo customers. */
class DemoCustomerFixtureTest {

    @Test
    void holdsThreeDistinctLowerCaseUuidsWithDisplayNames() {
        JsonNode customers = JsonMapper.shared()
                .readTree(SourceDescriptionsTest.read("fixtures/demo-customers.json"))
                .path("customers");

        assertThat(customers.isArray()).isTrue();
        List<String> ids = StreamSupport.stream(customers.spliterator(), false)
                .map(customer -> customer.path("customerId").asString())
                .toList();

        assertThat(ids).hasSize(3).doesNotHaveDuplicates();
        assertThat(ids).allSatisfy(id -> {
            assertThat(id).isEqualTo(id.toLowerCase());
            assertThat(UUID.fromString(id).toString()).isEqualTo(id);
        });
        assertThat(customers).allSatisfy(customer ->
                assertThat(customer.path("displayName").asString()).isNotBlank());
    }
}
