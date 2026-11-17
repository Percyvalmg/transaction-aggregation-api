package com.percyvalmasuku.txagg.e2e;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Compares id sets held by several sources with a reference set and names each one that differs. */
final class IdSets {

    private IdSets() {}

    /**
     * One line per source whose ids differ from {@code reference}, naming the source and the ids
     * missing from it and extra in it; empty when every source holds exactly the reference ids.
     */
    static List<String> differences(String referenceName, Set<String> reference, Map<String, Set<String>> sources) {
        List<String> lines = new ArrayList<>();
        sources.forEach((name, ids) -> {
            Set<String> missing = new TreeSet<>(reference);
            missing.removeAll(ids);
            Set<String> extra = new TreeSet<>(ids);
            extra.removeAll(reference);
            if (!missing.isEmpty() || !extra.isEmpty()) {
                lines.add("%s differs from %s: missing %s, extra %s".formatted(name, referenceName, missing, extra));
            }
        });
        return lines;
    }
}
