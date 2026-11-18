package com.percyvalmasuku.txagg.mocks.pos;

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
 * Every POS response the mock gives, read over HTTP, body and {@code Link} header, conforms to
 * {@code sources/pos.openapi.yaml} as packaged in the {@code contracts} jar. If the description
 * changes and the mock does not, this test fails.
 */
@RunningMock
class PosContractTest {

    static final String DESCRIPTION = "sources/pos.openapi.yaml";
    /** Far more pages of 7 than any customer's sales fill. */
    private static final int MAX_PAGES = 1000;
    private static final String PATH_TEMPLATE = "/pos/merchants/{merchantId}/sales";
    private static final String PATH = "/pos/merchants/%s/sales";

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
    void everyPageToTheEndConforms() {
        for (UUID demoCustomer : DemoCustomers.load()) {
            String next = TestHttp.posPath(demoCustomer, null, 7);
            int pages = 0;
            while (next != null && pages < MAX_PAGES) {
                HttpResponse<String> response = assertConforms(200, next);
                next = TestHttp.nextLink(response);
                pages++;
            }
            assertThat(next).as("reached the end within %d pages", MAX_PAGES).isNull();
            assertThat(pages).isGreaterThan(1);
        }
    }

    @Test
    void defaultPageConforms() {
        HttpResponse<String> response = assertConforms(200, PATH.formatted(customer));
        assertThat(response.headers().firstValue("Link")).isPresent();
    }

    @Test
    void caughtUpPageConforms() {
        String end = http.readPosToTheEnd(customer, null, 100).lastSaleId();
        assertConforms(200, TestHttp.posPath(customer, end, 100));
    }

    @Test
    void unknownMerchantConforms() {
        assertConforms(200, TestHttp.posPath(UUID.randomUUID(), null, 100));
    }

    @Test
    void largestPageConforms() {
        assertConforms(200, TestHttp.posPath(customer, null, 100));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "/pos/merchants/not-a-uuid/sales",
        "/pos/merchants/%S/sales",
        PATH + "?pageLimit=0",
        PATH + "?pageLimit=101",
        PATH + "?pageLimit=x",
        PATH + "?pageLimit=",
        PATH + "?startingAfter=",
        PATH + "?startingAfter=POS-999999"
    })
    void refusalConforms(String path) {
        assertConforms(400, path.formatted(customer));
    }

    @Test
    void emittedRecordsConform() {
        String end = http.readPosToTheEnd(customer, null, 100).lastSaleId();
        HttpResponse<String> emitted = http.postJson("/admin/emit", """
                {"source":"POS","customerId":"%s","count":2,"transactedAt":"2026-01-02T03:04:05.678Z"}
                """.formatted(customer));
        assertThat(emitted.statusCode()).as(emitted.body()).isEqualTo(200);

        HttpResponse<String> response = assertConforms(200, TestHttp.posPath(customer, end, 5));
        assertThat(json(response)).hasSize(2);
    }

    /** The guard works: a description whose required field is renamed rejects the mock's page. */
    @Test
    void aRenamedRequiredFieldIsDetected() {
        String renamed = description().replace("itemSummary", "itemText");
        assertThat(renamed).isNotEqualTo(description());

        ValidationReport report = validate(validator(renamed), http.get(TestHttp.posPath(customer, null, 5)));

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
        response.headers().firstValue("Link").ifPresent(link -> builder.withHeader("Link", link));
        return validator.validateResponse(PATH_TEMPLATE.replace("{merchantId}", customer.toString()),
                Request.Method.GET, builder.build());
    }

    private static OpenApiInteractionValidator validator(String description) {
        return OpenApiInteractionValidator.createForInlineApiSpecification(description).build();
    }

    static String description() {
        try (InputStream in = PosContractTest.class.getClassLoader().getResourceAsStream(DESCRIPTION)) {
            assertThat(in).as(DESCRIPTION + " from the contracts jar").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
