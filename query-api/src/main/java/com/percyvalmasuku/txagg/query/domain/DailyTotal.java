package com.percyvalmasuku.txagg.query.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

/**
 * The sum of one customer's transactions of one business date, currency and direction, whatever
 * their source, status or category: what cash flow is built from.
 */
public record DailyTotal(
        String currency, LocalDate businessDate, ReadTransaction.Direction direction, BigDecimal amount)
        implements Daily {

    public DailyTotal {
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(businessDate, "businessDate");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(amount, "amount");
    }
}
