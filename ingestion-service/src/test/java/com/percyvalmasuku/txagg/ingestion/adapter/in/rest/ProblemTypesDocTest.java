package com.percyvalmasuku.txagg.ingestion.adapter.in.rest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * {@code docs/problem-types.md}, shared with {@code query-api}: every row names the services that
 * answer with its code, and the rows naming {@code ingestion-service} are exactly this service's
 * {@link ProblemCode}s with their statuses.
 */
class ProblemTypesDocTest {

    private static final String SERVICE = "ingestion-service";
    private static final Set<String> SERVICES = Set.of("query-api", SERVICE);
    /** The start of {@code | `code` | status | served by | meaning |}. */
    private static final Pattern ROW =
            Pattern.compile("^\\|\\s*`(?<code>[a-z-]+)`\\s*\\|\\s*(?<status>\\d{3})\\s*\\|(?<by>[^|]*)\\|");

    @Test
    void theRowsNamingThisServiceAreItsCodesWithTheirStatuses() throws IOException {
        Map<String, Integer> documented = new TreeMap<>();
        List<String> codes = new ArrayList<>();
        for (Matcher row : rows()) {
            codes.add(row.group("code"));
            List<String> servedBy = Arrays.stream(row.group("by").split(",")).map(String::strip).toList();
            assertThat(SERVICES).as("services serving %s", row.group("code")).containsAll(servedBy);
            if (servedBy.contains(SERVICE)) {
                documented.put(row.group("code"), Integer.valueOf(row.group("status")));
            }
        }

        Map<ProblemCode, Integer> served = new EnumMap<>(ProblemCode.class);
        for (ProblemCode code : ProblemCode.values()) {
            served.put(code, code.status().value());
            assertThat(code.type()).isEqualTo(ProblemCode.TYPE_PREFIX + code.code());
        }
        assertThat(codes).as("each code listed once").doesNotHaveDuplicates();
        assertThat(documented).hasSameSizeAs(served);
        served.forEach((code, status) -> assertThat(documented).containsEntry(code.code(), status));
    }

    private static List<Matcher> rows() throws IOException {
        Path root = Path.of("").toAbsolutePath();
        while (!Files.exists(root.resolve("compose.yaml"))) {
            root = root.getParent();
            assertThat(root).as("repository root above the working directory").isNotNull();
        }
        return Files.readAllLines(root.resolve("docs/problem-types.md")).stream()
                .map(ROW::matcher)
                .filter(Matcher::lookingAt)
                .toList();
    }
}
