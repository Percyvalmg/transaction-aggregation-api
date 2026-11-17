package com.percyvalmasuku.txagg.mocks.admin;

import static com.percyvalmasuku.txagg.mocks.TestHttp.json;
import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.mocks.RunningMock;
import com.percyvalmasuku.txagg.mocks.TestHttp;
import com.percyvalmasuku.txagg.mocks.fixture.DemoCustomers;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import tools.jackson.databind.JsonNode;

/** {@code GET /admin/customers} lists the customers the mock holds records for, and changes nothing. */
@RunningMock
class AdminCustomersTest {

    @Value("${local.server.port}")
    private int port;

    private TestHttp http;

    @BeforeEach
    void setUp() {
        http = new TestHttp(port);
    }

    @Test
    void listsExactlyTheFixtureCustomersSortedAndOnce() {
        HttpResponse<String> response = http.get("/admin/customers");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/json"));
        List<String> listed = customers(json(response));
        List<String> fixture = DemoCustomers.load().stream().map(UUID::toString).sorted().toList();
        assertThat(listed).isEqualTo(fixture);
    }

    @Test
    void readingChangesNoSourceData() {
        UUID customer = DemoCustomers.load().getFirst();
        long before = http.cardTotal(customer);

        http.get("/admin/customers");
        http.get("/admin/customers");

        assertThat(http.cardTotal(customer)).isEqualTo(before);
    }

    @Test
    void refusedEmitForAStrangerAddsNoCustomer() {
        UUID stranger = UUID.randomUUID();
        List<String> before = customers(json(http.get("/admin/customers")));

        HttpResponse<String> refused = http.postJson("/admin/emit", """
                {"source":"CARD","customerId":"%s","count":1}""".formatted(stranger));

        assertThat(refused.statusCode()).isEqualTo(400);
        List<String> after = customers(json(http.get("/admin/customers")));
        assertThat(after).isEqualTo(before).doesNotContain(stranger.toString());
    }

    @Test
    void otherMethodsAreNotAllowed() {
        assertThat(http.postJson("/admin/customers", "{}").statusCode()).isEqualTo(405);
    }

    private static List<String> customers(JsonNode body) {
        List<String> ids = new ArrayList<>();
        body.path("customers").forEach(id -> ids.add(id.asString()));
        return ids;
    }
}
