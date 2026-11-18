package com.percyvalmasuku.txagg.mocks.admin;

import static com.percyvalmasuku.txagg.mocks.TestHttp.json;
import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.mocks.RunningMock;
import com.percyvalmasuku.txagg.mocks.TestHttp;
import java.math.BigDecimal;
import java.net.http.HttpResponse;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import tools.jackson.databind.JsonNode;

/** {@code GET|PUT|DELETE /admin/sources/{source}/faults} sets, reads and resets one source's faults. */
@RunningMock
class FaultControllerTest {

    /** The value of each field of a JSON object body. */
    private static final Pattern VALUE = Pattern.compile(":([^,}]+)");

    @Value("${local.server.port}")
    private int port;

    private TestHttp http;

    @BeforeEach
    void setUp() {
        http = new TestHttp(port);
    }

    @AfterEach
    void resetEverySource() {
        for (Source source : Source.values()) {
            http.delete(path(source.name()));
        }
    }

    @ParameterizedTest
    @EnumSource(Source.class)
    void everySourceStartsNormal(Source source) {
        HttpResponse<String> response = http.get(path(source.name()));

        assertThat(response.statusCode()).isEqualTo(200);
        assertNormal(json(response));
    }

    @Test
    void putReplacesTheSourcesSettingsAndGetReadsThem() {
        HttpResponse<String> put = http.putJson(path("POS"), """
                {"latencyMs":250,"hang":false,"errorRate":0.25,"failNext":7}""");

        assertThat(put.statusCode()).isEqualTo(200);
        assertSettings(json(put), 250, false, "0.25", 7);
        assertSettings(json(http.get(path("POS"))), 250, false, "0.25", 7);
    }

    @Test
    void putSetsOneSourceOnlyAndTheOthersStayNormal() {
        http.putJson(path("EFT"), """
                {"errorRate":1,"failNext":3}""");

        assertSettings(json(http.get(path("EFT"))), 0, false, "1", 3);
        for (String other : new String[] {"CARD", "CASH_VOUCHER", "POS"}) {
            assertNormal(json(http.get(path(other))));
        }
    }

    @Test
    void aFieldLeftOutIsNormalBecausePutReplacesEverySetting() {
        http.putJson(path("CARD"), """
                {"latencyMs":100,"errorRate":0.5,"failNext":2}""");

        HttpResponse<String> put = http.putJson(path("CARD"), """
                {"failNext":1}""");

        assertSettings(json(put), 0, false, "0", 1);
        assertSettings(json(http.get(path("CARD"))), 0, false, "0", 1);
    }

    @Test
    void anEmptyObjectIsNormal() {
        http.putJson(path("CARD"), """
                {"latencyMs":100}""");

        assertThat(http.putJson(path("CARD"), "{}").statusCode()).isEqualTo(200);
        assertNormal(json(http.get(path("CARD"))));
    }

    @Test
    void deleteResetsTheSourceToNormal() {
        http.putJson(path("CASH_VOUCHER"), """
                {"latencyMs":10,"hang":true,"errorRate":1,"failNext":5}""");
        http.putJson(path("POS"), """
                {"failNext":5}""");

        HttpResponse<String> reset = http.delete(path("CASH_VOUCHER"));

        assertThat(reset.statusCode()).isEqualTo(200);
        assertNormal(json(reset));
        assertNormal(json(http.get(path("CASH_VOUCHER"))));
        assertSettings(json(http.get(path("POS"))), 0, false, "0", 5);
    }

    @Test
    void theLargestValuesAreAccepted() {
        HttpResponse<String> put = http.putJson(path("CARD"), """
                {"latencyMs":60000,"hang":false,"errorRate":1.0,"failNext":1000}""");

        assertThat(put.statusCode()).isEqualTo(200);
        assertSettings(json(put), 60000, false, "1", 1000);
    }

    @ParameterizedTest
    @ValueSource(strings = {"FOO", "card", "Pos", "CASH-VOUCHER"})
    void anUnknownSourceIsRefusedOnEveryMethod(String source) {
        assertRefused(http.get(path(source)), source);
        assertRefused(http.putJson(path(source), "{}"), source);
        assertRefused(http.delete(path(source)), source);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"latencyMs\":-1}",
        "{\"latencyMs\":60001}",
        "{\"latencyMs\":1.5}",
        "{\"latencyMs\":\"100\"}",
        "{\"latencyMs\":null}",
        "{\"hang\":\"yes\"}",
        "{\"hang\":1}",
        "{\"errorRate\":2}",
        "{\"errorRate\":-0.1}",
        "{\"errorRate\":1.0001}",
        "{\"errorRate\":\"0.5\"}",
        "{\"errorRate\":1e400}",
        "{\"failNext\":-1}",
        "{\"failNext\":1001}",
        "{\"failNext\":2.5}",
        "{\"failNext\":99999999999}",
        "{\"unknown\":1}",
        "{\"failNext\":1,\"latency\":5}",
        "[]",
        "42",
        "not json",
        ""
    })
    void aBadBodyIsRefusedWithoutEchoingItAndChangesNothing(String body) {
        http.putJson(path("POS"), """
                {"failNext":4}""");

        HttpResponse<String> response = http.putJson(path("POS"), body);

        assertRefused(response, body);
        assertSettings(json(http.get(path("POS"))), 0, false, "0", 4);
    }

    @Test
    void aBodyNotSentAsJsonIsRefusedWithAReason() {
        http.putJson(path("POS"), "{\"failNext\":4}");

        HttpResponse<String> response = http.putText(path("POS"), "{\"failNext\":9}");

        assertRefused(response, "{\"failNext\":9}");
        assertSettings(json(http.get(path("POS"))), 0, false, "0", 4);
    }

    private static String path(String source) {
        return "/admin/sources/" + source + "/faults";
    }

    /** A refusal holds only the rule broken: no value sent, and no other field. */
    private static void assertRefused(HttpResponse<String> response, String sent) {
        assertThat(response.statusCode()).isEqualTo(400);
        JsonNode body = json(response);
        assertThat(body.propertyNames()).containsExactly("reason");
        String reason = body.path("reason").asString();
        assertThat(reason).isNotBlank();
        Matcher values = VALUE.matcher(sent);
        while (values.find()) {
            String value = values.group(1).replace("\"", "").strip();
            if (value.length() > 2) {
                assertThat(reason).doesNotContain(value);
            }
        }
        if (!sent.startsWith("{")) {
            assertThat(reason).doesNotContain(sent.isBlank() ? "\u0000" : sent);
        }
    }

    private static void assertNormal(JsonNode settings) {
        assertSettings(settings, 0, false, "0", 0);
    }

    private static void assertSettings(JsonNode settings, int latencyMs, boolean hang, String errorRate, int failNext) {
        assertThat(settings.propertyNames()).containsExactlyInAnyOrder("latencyMs", "hang", "errorRate", "failNext");
        assertThat(settings.path("latencyMs").intValue()).isEqualTo(latencyMs);
        assertThat(settings.path("hang").booleanValue()).isEqualTo(hang);
        assertThat(settings.path("errorRate").decimalValue()).isEqualByComparingTo(new BigDecimal(errorRate));
        assertThat(settings.path("failNext").intValue()).isEqualTo(failNext);
    }
}
