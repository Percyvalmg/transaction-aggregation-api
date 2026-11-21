package com.percyvalmasuku.txagg.query.domain;

import java.util.List;
import java.util.Objects;

/**
 * The spend of one currency over a range and in each of its periods (FR26). Amounts of different
 * currencies are never added together.
 *
 * @param total the whole range
 * @param periods every period of the range, in order; one without spend is at zero
 */
public record SpendByPeriod(String currency, Spend total, List<PeriodSpend> periods) {

    public SpendByPeriod {
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(total, "total");
        periods = List.copyOf(periods);
    }

    /** The spend of one period. */
    public record PeriodSpend(Period period, Spend spend) {}

    /**
     * The spend of each currency among {@code daily}, in currency-code order, over the periods of
     * {@code range} at {@code granularity}. A currency with no daily spend has no block.
     *
     * @throws IllegalArgumentException when a daily spend lies outside the range
     */
    public static List<SpendByPeriod> of(DateRange range, Granularity granularity, List<DailySpend> daily) {
        Objects.requireNonNull(range, "range");
        List<Period> periods = range.periods(granularity);
        return PeriodSums.of(periods, daily, DailySpend::spend, Spend.ZERO, Spend::plus).stream()
                .map(series -> new SpendByPeriod(series.currency(), series.total(),
                        PeriodSums.pair(periods, series.perPeriod(), PeriodSpend::new)))
                .toList();
    }
}
