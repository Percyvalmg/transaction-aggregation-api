package com.percyvalmasuku.txagg.categoriser.domain;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The ordered strategies of the categoriser (AD-7): asked in ascending {@link
 * CategorisationStrategy#order()}, the first match wins, and a {@link FallbackStrategy} the chain
 * adds itself is always last, so every transaction gets a category. The chain takes whatever
 * strategies it is given: a new one takes part without a change to the chain or to the others.
 */
public final class CategorisationChain {

    private final List<CategorisationStrategy> strategies;
    private final int rulesetVersion;

    /**
     * @param strategies the strategies to ask before the fallback, in any order; no two with the
     *     same order, none in the fallback's slot
     * @param rulesetVersion the version every result carries
     */
    public CategorisationChain(Collection<? extends CategorisationStrategy> strategies, int rulesetVersion) {
        Ruleset.requirePositive(rulesetVersion);
        Set<Integer> orders = new HashSet<>();
        for (CategorisationStrategy strategy : strategies) {
            if (strategy.order() == StrategyOrder.FALLBACK) {
                throw new IllegalArgumentException("the fallback slot is the chain's own: " + strategy);
            }
            if (!orders.add(strategy.order())) {
                throw new IllegalArgumentException("two strategies have the order " + strategy.order());
            }
        }
        List<CategorisationStrategy> ordered = new ArrayList<>(strategies);
        ordered.sort(Comparator.comparingInt(CategorisationStrategy::order));
        ordered.add(new FallbackStrategy());
        this.strategies = List.copyOf(ordered);
        this.rulesetVersion = rulesetVersion;
    }

    /** The strategies in the order they are asked, the fallback last. */
    public List<CategorisationStrategy> strategies() {
        return strategies;
    }

    /** The category of the transaction: never null, {@code UNCATEGORISED} when no rule matched. */
    public Categorisation categorise(TransactionToCategorise transaction) {
        for (CategorisationStrategy strategy : strategies) {
            var match = strategy.categorise(transaction);
            if (match.isPresent()) {
                return new Categorisation(match.get().categoryCode(), match.get().strategyId(), rulesetVersion);
            }
        }
        throw new IllegalStateException("the fallback always matches");
    }
}
