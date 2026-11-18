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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import tools.jackson.databind.JsonNode;

/** {@code POST /admin/emit} appends records at the end of arrival order, or refuses and appends none. */
@RunningMock
class AdminEmitTest {

    @Value("${local.server.port}")
    private int port;

    private TestHttp http;
    private UUID customer;
    private UUID otherCustomer;

    @BeforeEach
    void setUp() {
        http = new TestHttp(port);
        customer = DemoCustomers.load().get(1);
        otherCustomer = DemoCustomers.load().get(2);
    }

    @Test
    void emitAppendsRecordsAtTheEndAndListsTheirIds() {
        List<String> before = ids(http.allCardRecords(customer, 200));
        long otherBefore = http.cardTotal(otherCustomer);

        HttpResponse<String> response = emit("""
                {"source":"CARD","customerId":"%s","count":3}""".formatted(customer));

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = json(response);
        assertThat(body.path("source").asString()).isEqualTo("CARD");
        assertThat(body.path("customerId").asString()).isEqualTo(customer.toString());
        List<String> emitted = strings(body.path("transactionIds"));
        assertThat(emitted).hasSize(3).doesNotHaveDuplicates().doesNotContainAnyElementsOf(before);

        List<String> after = ids(http.allCardRecords(customer, 200));
        assertThat(after.subList(0, before.size())).isEqualTo(before);
        assertThat(after.subList(before.size(), after.size())).isEqualTo(emitted);
        assertThat(http.cardTotal(otherCustomer)).isEqualTo(otherBefore);
    }

    @Test
    void lateArrivalCarriesThePastTimeAndIsStillAppendedLast() {
        long before = http.cardTotal(customer);
        String past = "2025-03-01T06:30:00Z";

        HttpResponse<String> response = emit("""
                {"source":"CARD","customerId":"%s","count":2,"transactedAt":"%s"}""".formatted(customer, past));

        assertThat(response.statusCode()).isEqualTo(200);
        List<JsonNode> all = http.allCardRecords(customer, 200);
        assertThat(all).hasSize((int) before + 2);
        List<JsonNode> last = all.subList(all.size() - 2, all.size());
        assertThat(ids(last)).isEqualTo(strings(json(response).path("transactionIds")));
        assertThat(last).allSatisfy(cardRecord -> assertThat(cardRecord.path("transactedAt").asString()).isEqualTo(past));
        // Earlier in time than records already there, yet last in arrival order.
        assertThat(all.getFirst().path("transactedAt").asString()).isGreaterThan(past);
    }

    @Test
    void largestCountIsAccepted() {
        long before = http.cardTotal(otherCustomer);

        assertThat(emit("""
                {"source":"CARD","customerId":"%s","count":1000}""".formatted(otherCustomer)).statusCode())
                .isEqualTo(200);
        assertThat(http.cardTotal(otherCustomer)).isEqualTo(before + 1000);
    }

    @Test
    void eftRecordsAreEmittedAtTheEndOfTheEftSourceOnly() {
        List<String> before = eftIds(http.allEftRecords(customer, 100));
        long cardBefore = http.cardTotal(customer);

        HttpResponse<String> response = emit("""
                {"source":"EFT","customerId":"%s","count":2}""".formatted(customer));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json(response).path("source").asString()).isEqualTo("EFT");
        List<String> emitted = strings(json(response).path("transactionIds"));
        assertThat(emitted).hasSize(2).allMatch(id -> id.startsWith("EFT-")).doesNotContainAnyElementsOf(before);
        List<String> after = eftIds(http.allEftRecords(customer, 100));
        assertThat(after.subList(0, before.size())).isEqualTo(before);
        assertThat(after.subList(before.size(), after.size())).isEqualTo(emitted);
        assertThat(http.cardTotal(customer)).isEqualTo(cardBefore);
    }

    @Test
    void voucherEventsAreEmittedAtTheEndOfTheVoucherSourceOnly() {
        List<String> before = voucherIds(http.allVoucherRecords(customer, 500));
        long cardBefore = http.cardTotal(customer);
        long eftBefore = http.eftTotal(customer);

        HttpResponse<String> response = emit("""
                {"source":"CASH_VOUCHER","customerId":"%s","count":2}""".formatted(customer));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json(response).path("source").asString()).isEqualTo("CASH_VOUCHER");
        List<String> emitted = strings(json(response).path("transactionIds"));
        assertThat(emitted).hasSize(2).allMatch(id -> id.startsWith("CV-")).doesNotContainAnyElementsOf(before);
        List<String> after = voucherIds(http.allVoucherRecords(customer, 500));
        assertThat(after.subList(0, before.size())).isEqualTo(before);
        assertThat(after.subList(before.size(), after.size())).isEqualTo(emitted);
        assertThat(http.cardTotal(customer)).isEqualTo(cardBefore);
        assertThat(http.eftTotal(customer)).isEqualTo(eftBefore);
    }

    @Test
    void posSalesAreEmittedAtTheEndOfThePosSourceOnly() {
        List<String> before = posIds(http.allPosRecords(customer, 100));
        long cardBefore = http.cardTotal(customer);
        long eftBefore = http.eftTotal(customer);
        long voucherBefore = http.voucherTotal(customer);

        HttpResponse<String> response = emit("""
                {"source":"POS","customerId":"%s","count":2}""".formatted(customer));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json(response).path("source").asString()).isEqualTo("POS");
        List<String> emitted = strings(json(response).path("transactionIds"));
        assertThat(emitted).hasSize(2).allMatch(id -> id.startsWith("POS-")).doesNotContainAnyElementsOf(before);
        List<String> after = posIds(http.allPosRecords(customer, 100));
        assertThat(after.subList(0, before.size())).isEqualTo(before);
        assertThat(after.subList(before.size(), after.size())).isEqualTo(emitted);
        assertThat(http.cardTotal(customer)).isEqualTo(cardBefore);
        assertThat(http.eftTotal(customer)).isEqualTo(eftBefore);
        assertThat(http.voucherTotal(customer)).isEqualTo(voucherBefore);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"source\":\"BANK\",\"customerId\":\"%1$s\",\"count\":1}",
        "{\"source\":\"card\",\"customerId\":\"%1$s\",\"count\":1}",
        "{\"customerId\":\"%1$s\",\"count\":1}",
        "{\"source\":\"POS\",\"customerId\":\"%2$s\",\"count\":1}",
        "{\"source\":\"CARD\",\"customerId\":\"%2$s\",\"count\":1}",
        "{\"source\":\"CARD\",\"customerId\":\"not-a-uuid\",\"count\":1}",
        "{\"source\":\"CARD\",\"customerId\":\"%1$S\",\"count\":1}",
        "{\"source\":\"CARD\",\"count\":1}",
        "{\"source\":\"CARD\",\"customerId\":\"%1$s\",\"count\":0}",
        "{\"source\":\"CARD\",\"customerId\":\"%1$s\",\"count\":1001}",
        "{\"source\":\"CARD\",\"customerId\":\"%1$s\"}",
        "{\"source\":\"CARD\",\"customerId\":\"%1$s\",\"count\":\"two\"}",
        "{\"source\":\"CARD\",\"customerId\":\"%1$s\",\"count\":1,\"transactedAt\":\"yesterday\"}",
        "not json"
    })
    void refusedRequestAppendsNothing(String template) {
        UUID stranger = UUID.randomUUID();
        long before = http.cardTotal(customer);
        long eftBefore = http.eftTotal(customer);
        long voucherBefore = http.voucherTotal(customer);
        long posBefore = http.posTotal(customer);

        HttpResponse<String> response = emit(template.formatted(customer, stranger));

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(json(response).path("reason").asString()).isNotBlank();
        assertThat(http.cardTotal(customer)).isEqualTo(before);
        assertThat(http.cardTotal(stranger)).isZero();
        assertThat(http.eftTotal(customer)).isEqualTo(eftBefore);
        assertThat(http.eftTotal(stranger)).isZero();
        assertThat(http.voucherTotal(customer)).isEqualTo(voucherBefore);
        assertThat(http.voucherTotal(stranger)).isZero();
        assertThat(http.posTotal(customer)).isEqualTo(posBefore);
        assertThat(http.posTotal(stranger)).isZero();
    }

    private HttpResponse<String> emit(String body) {
        return http.postJson("/admin/emit", body);
    }

    private static List<String> ids(List<JsonNode> records) {
        return records.stream().map(cardRecord -> cardRecord.path("transactionId").asString()).toList();
    }

    private static List<String> eftIds(List<JsonNode> records) {
        return records.stream().map(eftRecord -> eftRecord.path("paymentId").asString()).toList();
    }

    private static List<String> voucherIds(List<JsonNode> records) {
        return records.stream().map(voucherEvent -> voucherEvent.path("voucherEventId").asString()).toList();
    }

    private static List<String> posIds(List<JsonNode> records) {
        return records.stream().map(sale -> sale.path("saleId").asString()).toList();
    }

    private static List<String> strings(JsonNode array) {
        List<String> ids = new ArrayList<>();
        array.forEach(id -> ids.add(id.asString()));
        return ids;
    }
}
