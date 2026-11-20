package com.percyvalmasuku.txagg.query.adapter.in.rest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * {@code docs/problem-types.md} lists every {@link ProblemCode} once with its status, and no other
 * code as served by {@code query-api}; no problem type is spelt out in the main sources outside the enum.
 */
class ProblemTypesDocTest {

    /** A concrete type such as {@code urn:txagg:problem:not-found}; the {@code <code>} placeholder is not one. */
    private static final Pattern SPELT_TYPE = Pattern.compile("urn:txagg:problem:[a-z]");
    /** Code, status and the "Served by" column, which names the services that answer with the code. */
    private static final Pattern ROW =
            Pattern.compile("^\\|\\s*`([a-z-]+)`\\s*\\|\\s*(\\d{3})\\s*\\|([^|]*)\\|");

    @Test
    void docListsEveryCodeOnceWithItsStatusAndNoOther() throws IOException {
        List<String[]> rows = Files.readAllLines(repository().resolve("docs/problem-types.md")).stream()
                .map(ROW::matcher)
                .filter(Matcher::lookingAt)
                .filter(row -> Arrays.stream(row.group(3).split(",")).map(String::strip).toList().contains("query-api"))
                .map(row -> new String[] {row.group(1), row.group(2)})
                .toList();

        Map<String, String> listed = new LinkedHashMap<>();
        rows.forEach(row -> assertThat(listed.put(row[0], row[1])).as("%s listed once", row[0]).isNull());
        Map<String, String> inCode = Arrays.stream(ProblemCode.values())
                .collect(Collectors.toMap(ProblemCode::code, code -> String.valueOf(code.status().value()),
                        (a, b) -> a, LinkedHashMap::new));

        assertThat(listed).isEqualTo(inCode);
    }

    @Test
    void typesAreUrnsAndDetailsAreFixedText() {
        for (ProblemCode code : ProblemCode.values()) {
            assertThat(code.type()).isEqualTo("urn:txagg:problem:" + code.code());
            assertThat(code.detail()).doesNotContain("{", "%s");
            assertThat(code.status().isError()).isTrue();
        }
    }

    @Test
    void noOtherMainSourceSpellsOutAProblemType() throws IOException {
        Path main = repository().resolve("query-api/src/main");
        try (Stream<Path> files = Files.walk(main)) {
            List<Path> spelling = files.filter(Files::isRegularFile)
                    .filter(file -> !file.getFileName().toString().equals("ProblemCode.java"))
                    .filter(file -> {
                        try {
                            return SPELT_TYPE.matcher(Files.readString(file)).find();
                        } catch (IOException _) {
                            return false;
                        }
                    })
                    .toList();
            assertThat(spelling).isEmpty();
        }
    }

    private static Path repository() {
        Path directory = Path.of("").toAbsolutePath();
        while (directory != null && !Files.exists(directory.resolve("compose.yaml"))) {
            directory = directory.getParent();
        }
        assertThat(directory).as("repository root").isNotNull();
        return directory;
    }
}
