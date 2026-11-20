package com.percyvalmasuku.txagg.query.adapter.in.rest;

import java.math.BigDecimal;

/** Money as the API writes it: a decimal string, never a JSON number (NFR2). */
final class DecimalStrings {

    private static final int MIN_DECIMALS = 2;

    private DecimalStrings() {}

    /**
     * Trailing zeros stripped, but never fewer than two decimals; never in exponent notation:
     * {@code 150.00}, {@code 12.3456}, {@code -30.50}, {@code 0.00}.
     */
    static String of(BigDecimal amount) {
        BigDecimal stripped = amount.stripTrailingZeros();
        if (stripped.scale() < MIN_DECIMALS) {
            stripped = stripped.setScale(MIN_DECIMALS);
        }
        return stripped.toPlainString();
    }
}
