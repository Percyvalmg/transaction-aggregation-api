package com.percyvalmasuku.txagg.mocks.cashvoucher;

import static com.percyvalmasuku.txagg.mocks.TestHttp.json;
import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.atlassian.oai.validator.report.ValidationReport;
import com.percyvalmasuku.txagg.mocks.RunningMock;
import com.percyvalmasuku.txagg.mocks.TestHttp;
import com.percyvalmasuku.txagg.mocks.fixture.DemoCustomers;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;

/**
 * Every cash-voucher response the mock gives, read over HTTP, conforms to
 * {@code sources/cash-voucher.openapi.yaml} as packaged in the {@code contracts} jar. If the
 * description changes and the mock does not, this test fails.
 */
@RunningMock
class CashVoucherContractTest {

    static final String DESCRIPTION = "sources/cash-voucher.openapi.yaml";
    /** Far more batches of 10 than any customer's events fill. */
    private static final int MAX_BATCHES = 1000;
    private static final String PATH = "/cash-vouchers/events";

    private final OpenApiInteractionValidator validator = validator(description());

    @Value("${local.server.port}")
    private int port;

    private TestHttp http;
    private UUID customer;

    @BeforeEach
    void setUp() {
        http = new TestHttp(port);
        customer = DemoCustomers.load().getFirst();
    }

    @Test
    void everyBatchToTheEndConforms() {
        for (UUID demoCustomer : DemoCustomers.load()) {
            long since = 0;
            boolean caughtUp = false;
            for (int batch = 0; batch < MAX_BATCHES && !caughtUp; batch++) {
                HttpResponse<String> response = assertConforms(200, TestHttp.voucherPath(demoCustomer, since, 10));
                caughtUp = json(response).path("events").isEmpty();
                since = json(response).path("lastSeq").asLong();
            }
            assertThat(caughtUp).as("reached the end within %d batches", MAX_BATCHES).isTrue();
        }
    }

    @Test
    void defaultBatchConforms() {
        assertConforms(200, PATH + "?accountRef=" + customer + "&sinceSeq=0");
    }

    @Test
    void caughtUpBatchConforms() {
        long end = http.readVouchersToTheEnd(customer, 0, 500).lastSeq();
        assertConforms(200, TestHttp.voucherPath(customer, end, 500));
    }

    @Test
    void beyondTheEndConforms() {
        assertConforms(200, TestHttp.voucherPath(customer, Long.MAX_VALUE, 500));
    }

    @Test
    void unknownAccountConforms() {
        assertConforms(200, TestHttp.voucherPath(UUID.randomUUID(), 0, 100));
    }

    @Test
    void largestBatchConforms() {
        assertConforms(200, TestHttp.voucherPath(customer, 0, 500));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        PATH + "?sinceSeq=0",
        PATH + "?accountRef=not-a-uuid&sinceSeq=0",
        PATH + "?accountRef=%S&sinceSeq=0",
        PATH + "?accountRef=%s",
        PATH + "?accountRef=%s&sinceSeq=-1",
        PATH + "?accountRef=%s&sinceSeq=x",
        PATH + "?accountRef=%s&sinceSeq=",
        PATH + "?accountRef=%s&sinceSeq=9223372036854775808",
        PATH + "?accountRef=%s&sinceSeq=0&max=0",
        PATH + "?accountRef=%s&sinceSeq=0&max=501",
        PATH + "?accountRef=%s&sinceSeq=0&max=x",
        PATH + "?accountRef=%s&sinceSeq=0&max="
    })
    void refusalConforms(String path) {
        assertConforms(400, path.formatted(customer));
    }

    @Test
    void emittedRecordsConform() {
        long end = http.readVouchersToTheEnd(customer, 0, 500).lastSeq();
        HttpResponse<String> emitted = http.postJson("/admin/emit", """
                {"source":"CASH_VOUCHER","customerId":"%s","count":2,"transactedAt":"2026-01-02T03:04:05.678Z"}
                """.formatted(customer));
        assertThat(emitted.statusCode()).as(emitted.body()).isEqualTo(200);

        HttpResponse<String> response = assertConforms(200, TestHttp.voucherPath(customer, end, 5));
        assertThat(json(response).path("events")).hasSize(2);
    }

    /** The guard works: a description whose required field is renamed rejects the mock's batch. */
    @Test
    void aRenamedRequiredFieldIsDetected() {
        String renamed = description().replace("outlet", "outletName");
        assertThat(renamed).isNotEqualTo(description());

        ValidationReport report = validate(validator(renamed), http.get(TestHttp.voucherPath(customer, 0, 5)));

        assertThat(report.hasErrors()).as(report.toString()).isTrue();
    }

    private HttpResponse<String> assertConforms(int status, String pathAndQuery) {
        HttpResponse<String> response = http.get(pathAndQuery);
        assertThat(response.statusCode()).as(pathAndQuery).isEqualTo(status);

        ValidationReport report = validate(validator, response);

        assertThat(report.getMessages()).as(pathAndQuery + " -> " + response.body()).isEmpty();
        return response;
    }

    private ValidationReport validate(OpenApiInteractionValidator validator, HttpResponse<String> response) {
        SimpleResponse.Builder builder = SimpleResponse.Builder.status(response.statusCode()).withBody(response.body());
        response.headers().firstValue("Content-Type").ifPresent(builder::withContentType);
        return validator.validateResponse(PATH, Request.Method.GET, builder.build());
    }

    private static OpenApiInteractionValidator validator(String description) {
        return OpenApiInteractionValidator.createForInlineApiSpecification(description).build();
    }

    static String description() {
        try (InputStream in = CashVoucherContractTest.class.getClassLoader().getResourceAsStream(DESCRIPTION)) {
            assertThat(in).as(DESCRIPTION + " from the contracts jar").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
