package com.percyvalmasuku.txagg.categoriser.domain;

import java.util.Objects;

/**
 * The categoriser's result for one transaction; it always has a category (AD-7).
 *
 * @param categoryCode the decided category
 * @param strategyId the strategy that decided it
 * @param rulesetVersion the version of the rules that decided it
 */
public record Categorisation(CategoryCode categoryCode, StrategyId strategyId, int rulesetVersion) {

    public Categorisation {
        Objects.requireNonNull(categoryCode, "categoryCode");
        Objects.requireNonNull(strategyId, "strategyId");
        Ruleset.requirePositive(rulesetVersion);
    }
}
