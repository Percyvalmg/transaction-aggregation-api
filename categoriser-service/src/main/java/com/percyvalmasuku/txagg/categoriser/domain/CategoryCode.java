package com.percyvalmasuku.txagg.categoriser.domain;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A category code of the taxonomy: upper snake case, stable, never a display name (AD-8).
 *
 * @param value the code, such as {@code RENT_AND_PREMISES}
 */
public record CategoryCode(String value) {

    static final Pattern UPPER_SNAKE = Pattern.compile("[A-Z][A-Z0-9]*+(?:_[A-Z0-9]++)*+");

    /** No rule matched: a real category, never "awaiting categorisation" (AD-7). */
    public static final CategoryCode UNCATEGORISED = new CategoryCode("UNCATEGORISED");

    public CategoryCode {
        Objects.requireNonNull(value, "value");
        if (!UPPER_SNAKE.matcher(value).matches()) {
            throw new IllegalArgumentException("not an upper snake case category code: " + value);
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
