package com.percyvalmasuku.txagg.query.domain;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * The cash flow of one currency (FR28, AD-9): the money in (credits) and out (debits) over a range
 * and in each of its periods. Every transaction counts, whatever its status or category. Amounts of
 * different currencies are never added together.
 *
 * @param currency ISO 4217 code
 * @param total the whole range
 * @param periods every period of the range, in order; one without transactions is at zero
 */
public record CashFlow(String currency, Flow total, List<PeriodFlow> periods) {

    public CashFlow {
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(total, "total");
        periods = List.copyOf(periods);
    }

    /** Money in and out; {@link #net()} is negative when more went out than came in. */
    public record Flow(BigDecimal inflow, BigDecimal outflow) {

        public static final Flow ZERO = new Flow(BigDecimal.ZERO, BigDecimal.ZERO);

        public Flow {
            Objects.requireNonNull(inflow, "inflow");
            Objects.requireNonNull(outflow, "outflow");
        }

        /** Inflow minus outflow. */
        public BigDecimal net() {
            return inflow.subtract(outflow);
        }

        Flow plus(Flow other) {
            return new Flow(inflow.add(other.inflow), outflow.add(other.outflow));
        }

        static Flow of(DailyTotal total) {
            return total.direction() == ReadTransaction.Direction.CREDIT
                    ? new Flow(total.amount(), BigDecimal.ZERO)
                    : new Flow(BigDecimal.ZERO, total.amount());
        }
    }

    /** The flow of one period. */
    public record PeriodFlow(Period period, Flow flow) {}

    /**
     * The cash flow of each currency among {@code totals}, in currency-code order, over the periods
     * of {@code range} at {@code granularity}. A currency with no total in the range has no block.
     *
     * @throws IllegalArgumentException when a total lies outside the range
     */
    public static List<CashFlow> of(DateRange range, Granularity granularity, List<DailyTotal> totals) {
        Objects.requireNonNull(range, "range");
        List<Period> periods = range.periods(granularity);
        return PeriodSums.of(periods, totals, Flow::of, Flow.ZERO, Flow::plus).stream()
                .map(series -> new CashFlow(series.currency(), series.total(),
                        PeriodSums.pair(periods, series.perPeriod(), PeriodFlow::new)))
                .toList();
    }
}
