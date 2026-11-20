package com.percyvalmasuku.txagg.categoriser.domain;

import java.util.Objects;

/**
 * One strategy's decision.
 *
 * @param categoryCode the decided category
 * @param strategyId the strategy that decided it
 */
public record CategoryMatch(CategoryCode categoryCode, StrategyId strategyId) {

    public CategoryMatch {
        Objects.requireNonNull(categoryCode, "categoryCode");
        Objects.requireNonNull(strategyId, "strategyId");
    }
}
