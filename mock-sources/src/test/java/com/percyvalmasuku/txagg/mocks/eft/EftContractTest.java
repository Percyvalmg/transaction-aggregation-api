package com.percyvalmasuku.txagg.mocks.eft;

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
 * Every EFT response the mock gives, read over HTTP, conforms to {@code sources/eft.openapi.yaml}
 * as packaged in the {@code contracts} jar. If the description changes and the mock does not, this
 * test fails.
 */
@RunningMock
class EftContractTest {

    static final String DESCRIPTION = "sources/eft.openapi.yaml";
    /** Far more batches of 10 than any customer's records fill. */
    private static final int MAX_BATCHES = 1000;
    private static final String TEMPLATE = "/eft/customers/{customerId}/payments";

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
            String after = null;
            boolean caughtUp = false;
            for (int batch = 0; batch < MAX_BATCHES && !caughtUp; batch++) {
                HttpResponse<String> response = assertConforms(200, TestHttp.eftPath(demoCustomer, after, 10));
                caughtUp = json(response).path("items").isEmpty();
                after = json(response).path("next").asString();
            }
            assertThat(caughtUp).as("reached the end within %d batches", MAX_BATCHES).isTrue();
        }
    }

    @Test
    void defaultBatchConforms() {
        assertConforms(200, "/eft/customers/" + customer + "/payments");
    }

    @Test
    void caughtUpBatchConforms() {
        String end = http.readEftToTheEnd(customer, null, 100).next();
        assertConforms(200, TestHttp.eftPath(customer, end, 100));
    }

    @Test
    void unknownCustomerConforms() {
        assertConforms(200, "/eft/customers/" + UUID.randomUUID() + "/payments");
    }

    @Test
    void largestBatchConforms() {
        assertConforms(200, TestHttp.eftPath(customer, null, 100));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "/eft/customers/not-a-uuid/payments",
        "/eft/customers/%S/payments",
        "/eft/customers/%s/payments?limit=0",
        "/eft/customers/%s/payments?limit=101",
        "/eft/customers/%s/payments?limit=x",
        "/eft/customers/%s/payments?limit=",
        "/eft/customers/%s/payments?after=",
        "/eft/customers/%s/payments?after=garbage!",
        "/eft/customers/%s/payments?after=ZWZ0Ojk5OTk5"
    })
    void refusalConforms(String path) {
        assertConforms(400, path.formatted(customer));
    }

    @Test
    void emittedRecordsConform() {
        String end = http.readEftToTheEnd(customer, null, 100).next();
        HttpResponse<String> emitted = http.postJson("/admin/emit", """
                {"source":"EFT","customerId":"%s","count":2,"transactedAt":"2026-01-02T03:04:05.678Z"}
                """.formatted(customer));
        assertThat(emitted.statusCode()).as(emitted.body()).isEqualTo(200);

        HttpResponse<String> response = assertConforms(200, TestHttp.eftPath(customer, end, 5));
        assertThat(json(response).path("items")).hasSize(2);
    }

    /** The guard works: a description whose required field is renamed rejects the mock's batch. */
    @Test
    void aRenamedRequiredFieldIsDetected() {
        String renamed = description().replace("counterpartyName", "counterpartyLabel");
        assertThat(renamed).isNotEqualTo(description());

        ValidationReport report = validate(validator(renamed), http.get(TestHttp.eftPath(customer, null, 5)));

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
        return validator.validateResponse(
                TEMPLATE.replace("{customerId}", customer.toString()), Request.Method.GET, builder.build());
    }

    private static OpenApiInteractionValidator validator(String description) {
        return OpenApiInteractionValidator.createForInlineApiSpecification(description).build();
    }

    static String description() {
        try (InputStream in = EftContractTest.class.getClassLoader().getResourceAsStream(DESCRIPTION)) {
            assertThat(in).as(DESCRIPTION + " from the contracts jar").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
