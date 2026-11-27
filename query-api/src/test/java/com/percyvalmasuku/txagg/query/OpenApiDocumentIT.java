package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The committed description {@code docs/openapi/query-api.json} is the one springdoc generates. On a
 * difference the generated one is written to {@code target/openapi/query-api.json}: review it and
 * copy it over the committed file.
 */
class OpenApiDocumentIT {

    static final String COMMITTED = "docs/openapi/query-api.json";

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();

    private static ApiContext api;

    @BeforeAll
    static void start() {
        api = ApiContext.start(DATABASE.properties());
    }

    @AfterAll
    static void stop() {
        if (api != null) {
            api.close();
        }
    }

    @Test
    void committedDescriptionIsTheGeneratedOne() throws Exception {
        JsonNode generated = generated();
        Path committed = ComposeFile.path(COMMITTED);

        JsonNode expected = Files.exists(committed) ? JsonMapper.shared().readTree(committed.toFile()) : null;
        if (!generated.equals(expected)) {
            Path written = Path.of("target", "openapi", "query-api.json").toAbsolutePath();
            Files.createDirectories(written.getParent());
            Files.writeString(written, pretty(generated) + "\n");
            fail(COMMITTED + " differs from the description springdoc generates; the generated one is "
                    + written + ". Review it and copy it to " + COMMITTED + ".");
        }
    }

    @Test
    void documentsTheVersionHeaderAndTheBearerScheme() throws Exception {
        JsonNode description = generated();

        JsonNode list = description.at("/paths/~1transactions/get");
        assertThat(list.isMissingNode()).as("GET /transactions documented").isFalse();
        assertThat(list.get("parameters").valueStream()
                        .anyMatch(parameter -> parameter.get("in").asString().equals("header")
                                && parameter.get("name").asString().equals("API-Version")))
                .as("API-Version header parameter")
                .isTrue();
        assertThat(description.at("/paths/~1categories/get").isMissingNode())
                .as("GET /categories documented")
                .isFalse();
        assertThat(description.at("/components/securitySchemes/bearer/scheme").asString()).isEqualTo("bearer");
        assertThat(description.at("/components/securitySchemes/bearer/type").asString()).isEqualTo("http");
        assertThat(description.at("/security/0").has("bearer")).as("bearer required globally").isTrue();
    }

    @Test
    void listsEveryFilterWithItsAllowedValues() throws Exception {
        JsonNode parameters = generated().at("/paths/~1transactions/get/parameters");
        Map<String, JsonNode> byName = new HashMap<>();
        parameters.forEach(parameter -> byName.put(parameter.get("name").asString(), parameter));

        for (String filter : List.of("from", "to", "categoryCode", "groupCode", "source", "direction",
                "status", "minAmount", "maxAmount")) {
            JsonNode parameter = byName.get(filter);
            assertThat(parameter).as(filter + " documented").isNotNull();
            assertThat(parameter.get("in").asString()).isEqualTo("query");
            assertThat(parameter.get("required").asBoolean()).as(filter + " optional").isFalse();
            JsonNode schema = parameter.get("schema");
            assertThat(schema.has("enum") || schema.has("pattern") || schema.has("format"))
                    .as(filter + " has its allowed values")
                    .isTrue();
        }
        assertThat(byName.get("source").get("schema").get("enum").valueStream().map(JsonNode::asString))
                .containsExactly("CARD", "EFT", "CASH_VOUCHER", "POS");
        assertThat(byName.get("from").get("schema").get("format").asString()).isEqualTo("date");
    }

    @Test
    void listsTheSearchWithItsLengthBounds() throws Exception {
        JsonNode list = generated().at("/paths/~1transactions/get");
        JsonNode q = list.get("parameters").valueStream()
                .filter(parameter -> parameter.get("name").asString().equals("q"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("q documented"));

        assertThat(list.get("operationId").asString()).isEqualTo("listTransactions");
        assertThat(q.get("in").asString()).isEqualTo("query");
        assertThat(q.get("required").asBoolean()).as("q optional").isFalse();
        assertThat(q.at("/schema/minLength").asInt()).isEqualTo(2);
        assertThat(q.at("/schema/maxLength").asInt()).isEqualTo(100);
    }

    @Test
    void documentsTheFourAggregateEndpointsWithTheirParametersAndSpendRules() throws Exception {
        JsonNode paths = JsonMapper.shared().readTree(ComposeFile.path(COMMITTED).toFile()).get("paths");
        Map<String, List<String>> parameters = Map.of(
                "/aggregates/cash-flow", List.of("from", "to", "granularity"),
                "/aggregates/spend/by-category", List.of("from", "to"),
                "/aggregates/spend/by-period", List.of("from", "to", "granularity"),
                "/aggregates/spend/by-source", List.of("from", "to"));

        parameters.forEach((path, names) -> {
            JsonNode get = paths.path(path).path("get");
            assertThat(get.isMissingNode()).as("GET %s documented", path).isFalse();
            List<JsonNode> query = get.path("parameters").valueStream()
                    .filter(parameter -> parameter.path("in").asString().equals("query"))
                    .toList();
            assertThat(query).extracting(parameter -> parameter.path("name").asString())
                    .as("query parameters of %s", path)
                    .containsExactlyInAnyOrderElementsOf(names);
            assertThat(query).as("query parameters of %s required", path)
                    .allMatch(parameter -> parameter.path("required").asBoolean());
            if (path.contains("/spend/")) {
                assertThat(get.path("description").asString()).as("description of %s", path)
                        .contains("awaitingCategorisation")
                        .containsIgnoringCase("transfers");
            }
        });
    }

    private static JsonNode generated() throws Exception {
        HttpResponse<String> response = api.get("/v3/api-docs");
        assertThat(response.statusCode()).isEqualTo(200);
        return JsonMapper.shared().readTree(response.body());
    }

    private static String pretty(JsonNode node) {
        return JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build().writeValueAsString(node);
    }
}
