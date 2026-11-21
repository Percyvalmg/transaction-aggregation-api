package com.percyvalmasuku.txagg.query.domain;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Spend (FR29, Story 4.2's rules): debits categorised to a category that counts toward spend, and
 * beside it the debits still awaiting categorisation, which are in no spend figure.
 *
 * @param spend debits whose category is not excluded from spend ({@code UNCATEGORISED} included)
 * @param awaitingCategorisation debits still {@code PENDING}
 */
public record Spend(BigDecimal spend, BigDecimal awaitingCategorisation) {

    public static final Spend ZERO = new Spend(BigDecimal.ZERO, BigDecimal.ZERO);

    public Spend {
        Objects.requireNonNull(spend, "spend");
        Objects.requireNonNull(awaitingCategorisation, "awaitingCategorisation");
    }

    public Spend plus(Spend other) {
        return new Spend(spend.add(other.spend), awaitingCategorisation.add(other.awaitingCategorisation));
    }
}
