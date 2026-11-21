package com.percyvalmasuku.txagg.query.domain;

import java.time.LocalDate;
import java.util.Objects;

/** The spend of one customer on one business date, in one currency, through one source. */
public record DailySpend(String currency, LocalDate businessDate, ReadTransaction.Source source, Spend spend)
        implements Daily {

    public DailySpend {
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(businessDate, "businessDate");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(spend, "spend");
    }
}
