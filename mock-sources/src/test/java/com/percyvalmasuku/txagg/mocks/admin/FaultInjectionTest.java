package com.percyvalmasuku.txagg.mocks.admin;

import static com.percyvalmasuku.txagg.mocks.TestHttp.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.percyvalmasuku.txagg.mocks.RunningMock;
import com.percyvalmasuku.txagg.mocks.TestHttp;
import com.percyvalmasuku.txagg.mocks.fixture.DemoCustomers;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;

/** Faults set through the admin endpoint act on one source's data path only. */
@RunningMock
class FaultInjectionTest {

    @Value("${local.server.port}")
    private int port;

    private TestHttp http;
    private UUID customer;
    private Map<Source, String> dataPaths;

    @BeforeEach
    void setUp() {
        http = new TestHttp(port);
        customer = DemoCustomers.load().getFirst();
        dataPaths = Map.of(
                Source.CARD, "/card/transactions?customerId=" + customer,
                Source.EFT, TestHttp.eftPath(customer, null, 10),
                Source.CASH_VOUCHER, TestHttp.voucherPath(customer, 0, 10),
                Source.POS, TestHttp.posPath(customer, null, 10));
    }

    @AfterEach
    void resetEverySource() {
        for (Source source : Source.values()) {
            http.delete(faults(source));
        }
    }

    @Test
    void anErrorRateOfOneFailsEveryCallOfThatSourceOnly() {
        http.putJson(faults(Source.POS), "{\"errorRate\":1}");

        for (int i = 0; i < 3; i++) {
            HttpResponse<String> failed = http.get(dataPaths.get(Source.POS));
            assertThat(failed.statusCode()).isEqualTo(503);
            assertThat(json(failed).path("error").asString()).isEqualTo("injected_failure");
            assertThat(failed.headers().firstValue("Content-Type")).hasValueSatisfying(
                    type -> assertThat(type).startsWith("application/json"));
        }
        for (Source other : new Source[] {Source.CARD, Source.EFT, Source.CASH_VOUCHER}) {
            assertThat(http.get(dataPaths.get(other)).statusCode()).as(other.name()).isEqualTo(200);
        }
    }

    @Test
    void anErrorRateOfZeroFailsNothing() {
        http.putJson(faults(Source.CARD), "{\"errorRate\":0}");

        for (int i = 0; i < 5; i++) {
            assertThat(http.get(dataPaths.get(Source.CARD)).statusCode()).isEqualTo(200);
        }
    }

    @Test
    void failNextFailsThatManyCallsCountingDownThenServes() {
        http.putJson(faults(Source.EFT), "{\"failNext\":2}");

        assertThat(http.get(dataPaths.get(Source.EFT)).statusCode()).isEqualTo(503);
        assertThat(json(http.get(faults(Source.EFT))).path("failNext").intValue()).isEqualTo(1);
        assertThat(http.get(dataPaths.get(Source.CARD)).statusCode()).as("other source").isEqualTo(200);
        assertThat(http.get(dataPaths.get(Source.EFT)).statusCode()).isEqualTo(503);
        assertThat(json(http.get(faults(Source.EFT))).path("failNext").intValue()).isZero();
        assertThat(http.get(dataPaths.get(Source.EFT)).statusCode()).isEqualTo(200);
    }

    @Test
    void latencyDelaysThatSourceOnly() {
        http.putJson(faults(Source.CASH_VOUCHER), "{\"latencyMs\":600}");

        long start = System.nanoTime();
        assertThat(http.get(dataPaths.get(Source.CASH_VOUCHER)).statusCode()).isEqualTo(200);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(600));

        start = System.nanoTime();
        assertThat(http.get(dataPaths.get(Source.CARD)).statusCode()).isEqualTo(200);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(600));
    }

    @Test
    void aHungSourceHoldsItsCallsUntilResetWhileTheOthersAreServed() throws Exception {
        http.putJson(faults(Source.POS), "{\"hang\":true}");

        CompletableFuture<HttpResponse<String>> held = http.getAsync(dataPaths.get(Source.POS));
        await().during(Duration.ofMillis(500)).atMost(Duration.ofSeconds(5)).until(() -> !held.isDone());
        for (Source other : new Source[] {Source.CARD, Source.EFT, Source.CASH_VOUCHER}) {
            assertThat(http.get(dataPaths.get(other)).statusCode()).as(other.name()).isEqualTo(200);
        }
        assertThat(held).isNotDone();

        http.delete(faults(Source.POS));

        assertThat(held.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
    }

    @Test
    void clearingTheHangReleasesHeldCallsWhichThenMeetTheNewSettings() throws Exception {
        http.putJson(faults(Source.CARD), "{\"hang\":true}");
        CompletableFuture<HttpResponse<String>> held = http.getAsync(dataPaths.get(Source.CARD));
        await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(5)).until(() -> !held.isDone());

        http.putJson(faults(Source.CARD), "{\"failNext\":1}");

        assertThat(held.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(503);
        assertThat(http.get(dataPaths.get(Source.CARD)).statusCode()).isEqualTo(200);
    }

    @Test
    void theAdminEndpointsAndActuatorAreNeverFaulted() {
        for (Source source : Source.values()) {
            http.putJson(faults(source), "{\"errorRate\":1,\"failNext\":1000}");
        }

        assertThat(http.get("/admin/customers").statusCode()).isEqualTo(200);
        assertThat(http.postJson("/admin/emit", """
                {"source":"POS","customerId":"%s","count":1}""".formatted(customer)).statusCode())
                .isEqualTo(200);
        assertThat(http.get(faults(Source.POS)).statusCode()).isEqualTo(200);
        assertThat(http.get("/actuator/health/readiness").statusCode()).isEqualTo(200);
        assertThat(json(http.get(faults(Source.POS))).path("failNext").intValue())
                .as("no admin call counted down").isEqualTo(1000);
    }

    private static String faults(Source source) {
        return "/admin/sources/" + source.name() + "/faults";
    }
}
