package com.percyvalmasuku.txagg.categoriser.domain;

import java.util.Objects;

/**
 * Which strategy decided a category. A value rather than an enum, so that a new strategy brings its
 * own id without editing this type (AD-7).
 *
 * @param value upper snake case, such as {@code MCC}
 */
public record StrategyId(String value) {

    /** The merchant category code mapping. */
    public static final StrategyId MCC = new StrategyId("MCC");

    /** The keyword rules on the description. */
    public static final StrategyId KEYWORD = new StrategyId("KEYWORD");

    /** No rule matched. */
    public static final StrategyId FALLBACK = new StrategyId("FALLBACK");

    public StrategyId {
        Objects.requireNonNull(value, "value");
        if (!CategoryCode.UPPER_SNAKE.matcher(value).matches()) {
            throw new IllegalArgumentException("not an upper snake case strategy id: " + value);
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
