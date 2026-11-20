package com.percyvalmasuku.txagg.categoriser.domain;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The global keyword rules, for a transaction without a merchant category code. Rules are tried in
 * descending priority; the first whose keyword the description holds decides.
 */
public final class KeywordStrategy implements CategorisationStrategy {

    private final List<KeywordRule> rules;

    /** @param rules the rules in any order; no two with the same priority */
    public KeywordStrategy(List<KeywordRule> rules) {
        Set<Integer> priorities = new HashSet<>();
        for (KeywordRule rule : rules) {
            if (!priorities.add(rule.priority())) {
                throw new IllegalArgumentException("two keyword rules have the priority " + rule.priority());
            }
        }
        this.rules = rules.stream()
                .sorted(Comparator.comparingInt(KeywordRule::priority).reversed())
                .toList();
    }

    @Override
    public int order() {
        return StrategyOrder.KEYWORD;
    }

    @Override
    public Optional<CategoryMatch> categorise(TransactionToCategorise transaction) {
        if (transaction.hasMcc()) {
            return Optional.empty();
        }
        return rules.stream()
                .filter(rule -> rule.matches(transaction.description()))
                .findFirst()
                .map(rule -> new CategoryMatch(rule.categoryCode(), StrategyId.KEYWORD));
    }
}
