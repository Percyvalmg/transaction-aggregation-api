package com.percyvalmasuku.txagg.mocks.card;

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
 * Every card response the mock gives, read over HTTP, conforms to {@code sources/card.openapi.yaml}
 * as packaged in the {@code contracts} jar. If the description changes and the mock does not, this
 * test fails.
 */
@RunningMock
class CardContractTest {

    static final String DESCRIPTION = "sources/card.openapi.yaml";
    private static final String PATH = "/card/transactions";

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
    void pagesConform() {
        for (UUID demoCustomer : DemoCustomers.load()) {
            for (int page = 0; page < 4; page++) {
                assertConforms(200, "?customerId=" + demoCustomer + "&page=" + page + "&size=10");
            }
        }
    }

    @Test
    void defaultPageConforms() {
        assertConforms(200, "?customerId=" + customer);
    }

    @Test
    void pagePastTheEndConforms() {
        assertConforms(200, "?customerId=" + customer + "&page=100000");
    }

    @Test
    void unknownCustomerConforms() {
        assertConforms(200, "?customerId=" + UUID.randomUUID());
    }

    @Test
    void largestPageConforms() {
        assertConforms(200, "?customerId=" + customer + "&size=200");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "?customerId=not-a-uuid",
        "?customerId=%S",
        "?customerId=%s&page=-1",
        "?customerId=%s&page=x",
        "?customerId=%s&size=0",
        "?customerId=%s&size=201",
        "?customerId=%s&size="
    })
    void refusalConforms(String query) {
        assertConforms(400, query.formatted(customer));
    }

    @Test
    void emittedRecordsConform() {
        HttpResponse<String> emitted = http.postJson("/admin/emit", """
                {"source":"CARD","customerId":"%s","count":2,"transactedAt":"2026-01-02T03:04:05.678Z"}
                """.formatted(customer));
        assertThat(emitted.statusCode()).as(emitted.body()).isEqualTo(200);

        long total = http.cardTotal(customer);
        assertConforms(200, "?customerId=" + customer + "&page=" + ((total - 1) / 5) + "&size=5");
    }

    /** The guard works: a description whose required field is renamed rejects the mock's page. */
    @Test
    void aRenamedRequiredFieldIsDetected() {
        String renamed = description().replace("merchantName", "merchantLabel");
        assertThat(renamed).isNotEqualTo(description());

        ValidationReport report = validate(validator(renamed), http.get(PATH + "?customerId=" + customer));

        assertThat(report.hasErrors()).as(report.toString()).isTrue();
    }

    private void assertConforms(int status, String query) {
        HttpResponse<String> response = http.get(PATH + query);
        assertThat(response.statusCode()).as(query).isEqualTo(status);

        ValidationReport report = validate(validator, response);

        assertThat(report.getMessages()).as(query + " -> " + response.body()).isEmpty();
    }

    private static ValidationReport validate(OpenApiInteractionValidator validator, HttpResponse<String> response) {
        SimpleResponse.Builder builder = SimpleResponse.Builder.status(response.statusCode()).withBody(response.body());
        response.headers().firstValue("Content-Type").ifPresent(builder::withContentType);
        return validator.validateResponse(PATH, Request.Method.GET, builder.build());
    }

    private static OpenApiInteractionValidator validator(String description) {
        return OpenApiInteractionValidator.createForInlineApiSpecification(description).build();
    }

    static String description() {
        try (InputStream in = CardContractTest.class.getClassLoader().getResourceAsStream(DESCRIPTION)) {
            assertThat(in).as(DESCRIPTION + " from the contracts jar").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
