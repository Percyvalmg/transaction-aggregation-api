package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code GET /categories} of Story 3.1 over HTTP with signed test tokens: the taxonomy file as the
 * API shows it, the same for every customer, and the problem body of every refusal.
 */
class CategoriesApiIT {

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();
    private static final TestTokens TOKENS = TestTokens.start();
    private static final String PROBLEM_JSON = "application/problem+json";

    private static ApiContext api;

    @BeforeAll
    static void start() {
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.putAll(TOKENS.properties());
        api = ApiContext.start(properties);
    }

    @AfterAll
    static void stop() {
        if (api != null) {
            api.close();
        }
        TOKENS.close();
    }

    @Test
    void showsEveryGroupWithItsCategoriesAsTheFileHoldsThem() throws Exception {
        HttpResponse<String> response = api.get("/categories", bearer(TOKENS.forCustomer(UUID.randomUUID())));

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/json"));
        JsonNode body = JsonMapper.shared().readTree(response.body());
        assertThat(body).isEqualTo(expected());
        assertThat(body.get("groups")).hasSize(7);
        assertThat(body.get("groups").valueStream().mapToInt(group -> group.get("categories").size()).sum())
                .isEqualTo(20);
    }

    @Test
    void isTheSameForEveryCustomer() throws Exception {
        HttpResponse<String> a = api.get("/categories", bearer(TOKENS.forCustomer(UUID.randomUUID())));
        HttpResponse<String> b = api.get("/categories", bearer(TOKENS.forCustomer(UUID.randomUUID())));

        assertThat(a.statusCode()).isEqualTo(200);
        assertThat(b.body()).isEqualTo(a.body());
    }

    @Test
    void versionOneIsServedAndAnotherIsRefused() throws Exception {
        String token = TOKENS.forCustomer(UUID.randomUUID());

        HttpResponse<String> one = api.get("/categories", "Authorization", "Bearer " + token, "API-Version", "1");
        HttpResponse<String> two = api.get("/categories", "Authorization", "Bearer " + token, "API-Version", "2");

        assertThat(one.statusCode()).isEqualTo(200);
        assertThat(one.body()).isEqualTo(api.get("/categories", bearer(token)).body());
        assertProblem(two, 400, "unsupported-api-version");
    }

    @Test
    void withoutATokenItIsUnauthenticated() throws Exception {
        HttpResponse<String> response = api.get("/categories");

        assertProblem(response, 401, "unauthenticated");
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
    }

    @Test
    void aBadlySignedTokenIsUnauthenticated() throws Exception {
        assertProblem(api.get("/categories", bearer(TOKENS.badSignature(UUID.randomUUID()))),
                401, "unauthenticated");
    }

    @Test
    void aTokenWithoutCustomerIdIsForbidden() throws Exception {
        assertProblem(api.get("/categories", bearer(TOKENS.withoutCustomer())), 403, "forbidden");
    }

    @Test
    void theTaxonomyAndARefusalConformToTheCommittedDescription() throws Exception {
        OpenApiInteractionValidator validator = OpenApiInteractionValidator
                .createForInlineApiSpecification(Files.readString(ComposeFile.path(OpenApiDocumentIT.COMMITTED)))
                .build();

        HttpResponse<String> taxonomy = api.get("/categories", bearer(TOKENS.forCustomer(UUID.randomUUID())));
        HttpResponse<String> unauthenticated = api.get("/categories");

        for (HttpResponse<String> response : List.of(taxonomy, unauthenticated)) {
            String contentType = response.headers().firstValue("Content-Type").orElseThrow();
            assertThat(validator.validateResponse("/categories", Request.Method.GET,
                                    SimpleResponse.Builder.status(response.statusCode())
                                            .withContentType(contentType)
                                            .withBody(response.body())
                                            .build())
                            .getMessages())
                    .as(response.body())
                    .isEmpty();
        }
    }

    /** The response the file implies: its groups and categories, without its description. */
    private static JsonNode expected() {
        JsonNode file = JsonMapper.shared().readTree(read("taxonomy/category-taxonomy.json"));
        ObjectNode expected = JsonMapper.shared().createObjectNode();
        ArrayNode groups = expected.putArray("groups");
        for (JsonNode group : file.get("groups")) {
            ObjectNode view = groups.addObject()
                    .put("code", group.get("code").asString())
                    .put("name", group.get("name").asString());
            ArrayNode categories = view.putArray("categories");
            for (JsonNode category : group.get("categories")) {
                categories.addObject()
                        .put("code", category.get("code").asString())
                        .put("name", category.get("name").asString())
                        .put("excludedFromSpend", category.get("excludedFromSpend").asBoolean());
            }
        }
        return expected;
    }

    private static String read(String resource) {
        try (InputStream in = CategoriesApiIT.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as(resource + " on the classpath").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String[] bearer(String token) {
        return new String[] {"Authorization", "Bearer " + token};
    }

    private static void assertProblem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith(PROBLEM_JSON));
        JsonNode problem = JsonMapper.shared().readTree(response.body());
        assertThat(problem.get("type").asString()).isEqualTo("urn:txagg:problem:" + code);
        assertThat(problem.get("status").asInt()).isEqualTo(status);
    }
}
