package com.percyvalmasuku.txagg.categoriser.domain;

import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The global MCC mapping, for a transaction with a merchant category code. Codes are four-character
 * strings compared as given, so {@code 0742} is never {@code 742}. A code without a mapping finds
 * nothing here; since the keyword rules skip a transaction with a code, it reaches the fallback.
 */
public final class MccStrategy implements CategorisationStrategy {

    private static final Pattern FOUR_DIGITS = Pattern.compile("\\d{4}");

    private final Map<String, CategoryCode> mapping;

    /** @param mapping the category of each four-digit merchant category code */
    public MccStrategy(Map<String, CategoryCode> mapping) {
        for (String mcc : mapping.keySet()) {
            if (!FOUR_DIGITS.matcher(mcc).matches()) {
                throw new IllegalArgumentException("not a four-digit merchant category code: " + mcc);
            }
        }
        this.mapping = Map.copyOf(mapping);
    }

    @Override
    public int order() {
        return StrategyOrder.MCC;
    }

    @Override
    public Optional<CategoryMatch> categorise(TransactionToCategorise transaction) {
        if (!transaction.hasMcc()) {
            return Optional.empty();
        }
        return Optional.ofNullable(mapping.get(transaction.mcc()))
                .map(category -> new CategoryMatch(category, StrategyId.MCC));
    }
}
