package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The four-way check names the source that differs and the ids it is missing or adds. */
class IdSetsTest {

    private static final Set<String> FIXTURE = Set.of("a", "b", "c");

    @Test
    void equalSetsHaveNoDifference() {
        Map<String, Set<String>> sources = new LinkedHashMap<>();
        sources.put("realm", Set.of("c", "b", "a"));
        sources.put("registry", Set.of("a", "b", "c"));

        assertThat(IdSets.differences("fixture", FIXTURE, sources)).isEmpty();
    }

    @Test
    void eachDifferingSourceIsNamedWithItsMissingAndExtraIds() {
        Map<String, Set<String>> sources = new LinkedHashMap<>();
        sources.put("realm", Set.of("a", "b", "c"));
        sources.put("registry", Set.of("a", "b"));
        sources.put("mock", Set.of("a", "b", "c", "d"));

        assertThat(IdSets.differences("fixture", FIXTURE, sources)).containsExactly(
                "registry differs from fixture: missing [c], extra []",
                "mock differs from fixture: missing [], extra [d]");
    }
}
