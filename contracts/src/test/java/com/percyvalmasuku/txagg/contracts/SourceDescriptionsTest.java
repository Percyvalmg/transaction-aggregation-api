package com.percyvalmasuku.txagg.contracts;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The four source descriptions are valid OpenAPI and differ from each other as AD-12 requires. */
class SourceDescriptionsTest {

    private static final List<String> SOURCES = List.of("card", "eft", "cash-voucher", "pos");

    /** The parameter naming the customer, recognised by its description. */
    private static final String CUSTOMER_PARAMETER = "The customer, as a lower-case UUID.";

    @ParameterizedTest
    @ValueSource(strings = {"card", "eft", "cash-voucher", "pos"})
    void parsesWithoutErrorAsOpenApi303(String source) {
        SwaggerParseResult result = parse(source);

        assertThat(result.getMessages()).as(source).isEmpty();
        assertThat(result.getOpenAPI()).as(source).isNotNull();
        assertThat(result.getOpenAPI().getOpenapi()).as(source).isEqualTo("3.0.3");
        assertThat(result.getOpenAPI().getPaths()).as(source).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"card", "eft", "cash-voucher", "pos"})
    void statesArrivalOrderAndIdUniqueness(String source) {
        String description = parse(source).getOpenAPI().getInfo().getDescription();

        assertThat(description).as(source)
                .contains("returned in arrival order")
                .contains("unique across all customers of this source")
                .contains("append-only");
    }

    @ParameterizedTest
    @ValueSource(strings = {"card", "eft", "cash-voucher", "pos"})
    void definesAnErrorBodyAndAnExample(String source) {
        Operation operation = operation(source);

        assertThat(operation.getResponses()).as(source).containsKeys("200", "400");
        assertThat(operation.getResponses().get("200").getContent().get("application/json").getExample())
                .as(source).isNotNull();
        assertThat(operation.getResponses().get("400").getContent().get("application/json").getSchema())
                .as(source).isNotNull();
    }

    @Test
    void pathsDifferPairwise() {
        assertPairwiseDistinct(source -> parse(source).getOpenAPI().getPaths().keySet().iterator().next());
    }

    @Test
    void customerParametersDifferPairwise() {
        Map<String, String> customer = SOURCES.stream().collect(Collectors.toMap(
                Function.identity(),
                source -> {
                    List<Parameter> matching = operation(source).getParameters().stream()
                            .filter(parameter -> CUSTOMER_PARAMETER.equals(parameter.getDescription()))
                            .toList();
                    assertThat(matching).as(source).hasSize(1);
                    Parameter parameter = matching.getFirst();
                    assertThat(parameter.getRequired()).as(source).isTrue();
                    assertThat(parameter.getSchema().getFormat()).as(source).isEqualTo("uuid");
                    return parameter.getIn() + ":" + parameter.getName();
                }));

        assertPairwiseDistinct(customer::get);
    }

    @Test
    void paginationParametersDifferPairwise() {
        assertPairwiseDistinct(source -> operation(source).getParameters().stream()
                .filter(parameter -> !CUSTOMER_PARAMETER.equals(parameter.getDescription()))
                .map(Parameter::getName)
                .collect(Collectors.toCollection(TreeSet::new))
                .toString());
    }

    @Test
    void recordFieldSetsDifferPairwise() {
        assertPairwiseDistinct(source -> recordFields(source).toString());
    }

    @Test
    void responseEnvelopesDifferPairwise() {
        assertPairwiseDistinct(source -> {
            Schema<?> body = successSchema(source);
            return "array".equals(body.getType())
                    ? "bare array"
                    : new TreeSet<>(body.getProperties().keySet()).toString();
        });
    }

    @Test
    void cardRecordHasTheFieldsLaterStoriesMapFrom() {
        assertThat(recordFields("card")).containsExactlyInAnyOrder(
                "transactionId", "amountMinor", "currency", "type", "transactedAt",
                "merchantName", "mcc", "maskedCard");
    }

    private static Set<String> recordFields(String source) {
        Schema<?> body = successSchema(source);
        Schema<?> record;
        if ("array".equals(body.getType())) {
            record = body.getItems();
        } else {
            List<Schema<?>> arrays = new ArrayList<>();
            body.getProperties().values().stream()
                    .filter(property -> "array".equals(property.getType()))
                    .forEach(arrays::add);
            assertThat(arrays).as(source).hasSize(1);
            record = arrays.getFirst().getItems();
        }
        assertThat(record.getRequired()).as(source)
                .containsExactlyInAnyOrderElementsOf(record.getProperties().keySet());
        return new TreeSet<>(record.getProperties().keySet());
    }

    private static Schema<?> successSchema(String source) {
        return operation(source).getResponses().get("200").getContent().get("application/json").getSchema();
    }

    private static Operation operation(String source) {
        OpenAPI api = parse(source).getOpenAPI();
        PathItem path = api.getPaths().values().iterator().next();
        assertThat(path.readOperations()).as(source).hasSize(1);
        return path.getGet();
    }

    private static void assertPairwiseDistinct(Function<String, String> feature) {
        Map<String, String> values = SOURCES.stream().collect(Collectors.toMap(Function.identity(), feature));
        for (int i = 0; i < SOURCES.size(); i++) {
            for (int j = i + 1; j < SOURCES.size(); j++) {
                String a = SOURCES.get(i);
                String b = SOURCES.get(j);
                assertThat(values.get(a)).as(a + " versus " + b).isNotEqualTo(values.get(b));
            }
        }
    }

    static SwaggerParseResult parse(String source) {
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        options.setResolveFully(true);
        return new OpenAPIV3Parser().readContents(read("sources/" + source + ".openapi.yaml"), null, options);
    }

    static String read(String resource) {
        try (InputStream in = SourceDescriptionsTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as(resource + " on the classpath").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
