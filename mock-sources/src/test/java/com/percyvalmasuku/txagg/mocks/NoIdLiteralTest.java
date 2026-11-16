package com.percyvalmasuku.txagg.mocks;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.mocks.fixture.DemoCustomers;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The fixture is the only place the demo customer ids are written: no source file of
 * {@code contracts} or {@code mock-sources}, tests included, holds one of them as a literal.
 */
class NoIdLiteralTest {

    /** Maven runs tests from the module directory. */
    private static final Path MODULE = Path.of("").toAbsolutePath();

    private static final List<Path> SOURCE_TREES = List.of(
            MODULE.resolve("src"), MODULE.resolveSibling("contracts").resolve("src"));
    private static final Path FIXTURE = MODULE.resolveSibling("contracts")
            .resolve("src/main/resources").resolve(DemoCustomers.FIXTURE);

    @Test
    void noFixtureIdIsWrittenOutsideTheFixture() throws IOException {
        List<UUID> ids = DemoCustomers.load();
        assertThat(FIXTURE).exists();
        assertThat(Files.readString(FIXTURE)).contains(ids.getFirst().toString());

        List<String> offenders = new ArrayList<>();
        int scanned = 0;
        for (Path tree : SOURCE_TREES) {
            assertThat(tree).isDirectory();
            try (Stream<Path> files = Files.walk(tree)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    if (file.toAbsolutePath().normalize().equals(FIXTURE.normalize())) {
                        continue;
                    }
                    scanned++;
                    String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8)
                            .toLowerCase(Locale.ROOT);
                    for (UUID id : ids) {
                        if (text.contains(id.toString()) || text.contains(id.toString().replace("-", ""))) {
                            offenders.add(MODULE.getParent().relativize(file) + " holds a demo customer id");
                        }
                    }
                }
            }
        }

        assertThat(scanned).isGreaterThan(10);
        assertThat(offenders).isEmpty();
    }
}
