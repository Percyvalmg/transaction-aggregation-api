package com.percyvalmasuku.txagg.ingestion.application;

import com.percyvalmasuku.txagg.ingestion.domain.CanonicalCandidate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * One page fetched from a source.
 *
 * @param candidates the records of the page in arrival order; empty means caught up
 * @param nextCursor where the following page starts; required when there are candidates
 */
public record SourcePage(List<CanonicalCandidate> candidates, Optional<String> nextCursor) {

    public SourcePage {
        candidates = List.copyOf(candidates);
        Objects.requireNonNull(nextCursor, "nextCursor");
        if (!candidates.isEmpty() && nextCursor.isEmpty()) {
            throw new IllegalArgumentException("a page with records must say where the next page starts");
        }
    }

    /** The page of a customer who is caught up. */
    public static SourcePage empty() {
        return new SourcePage(List.of(), Optional.empty());
    }

    public static SourcePage of(List<CanonicalCandidate> candidates, String nextCursor) {
        return new SourcePage(candidates, Optional.of(nextCursor));
    }

    public boolean isEmpty() {
        return candidates.isEmpty();
    }
}
