package com.percyvalmasuku.txagg.query.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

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

        static Flow of(ReadTransaction.Direction direction, BigDecimal amount) {
            return direction == ReadTransaction.Direction.CREDIT
                    ? new Flow(amount, BigDecimal.ZERO)
                    : new Flow(BigDecimal.ZERO, amount);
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
        Map<String, Flow[]> byCurrency = new TreeMap<>();
        for (DailyTotal total : totals) {
            Flow[] flows = byCurrency.computeIfAbsent(total.currency(), currency -> zeros(periods.size()));
            int index = indexOf(periods, total);
            flows[index] = flows[index].plus(Flow.of(total.direction(), total.amount()));
        }
        List<CashFlow> blocks = new ArrayList<>();
        byCurrency.forEach((currency, flows) -> {
            List<PeriodFlow> series = new ArrayList<>(flows.length);
            Flow sum = Flow.ZERO;
            for (int i = 0; i < flows.length; i++) {
                series.add(new PeriodFlow(periods.get(i), flows[i]));
                sum = sum.plus(flows[i]);
            }
            blocks.add(new CashFlow(currency, sum, series));
        });
        return blocks;
    }

    /** Periods are in order and without gaps, so the first one that ends on or after the date holds it. */
    private static int indexOf(List<Period> periods, DailyTotal total) {
        int index = 0;
        while (index < periods.size() && periods.get(index).end().isBefore(total.businessDate())) {
            index++;
        }
        if (index == periods.size() || !periods.get(index).contains(total.businessDate())) {
            throw new IllegalArgumentException("a daily total lies outside the range");
        }
        return index;
    }

    private static Flow[] zeros(int size) {
        Flow[] flows = new Flow[size];
        Arrays.fill(flows, Flow.ZERO);
        return flows;
    }
}
