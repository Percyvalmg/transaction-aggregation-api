package com.percyvalmasuku.txagg.categoriser.domain;

import java.util.Optional;

/** The last strategy of every chain: no rule matched, so {@code UNCATEGORISED} (AD-7). */
public final class FallbackStrategy implements CategorisationStrategy {

    private static final CategoryMatch UNCATEGORISED =
            new CategoryMatch(CategoryCode.UNCATEGORISED, StrategyId.FALLBACK);

    @Override
    public int order() {
        return StrategyOrder.FALLBACK;
    }

    @Override
    public Optional<CategoryMatch> categorise(TransactionToCategorise transaction) {
        return Optional.of(UNCATEGORISED);
    }
}
