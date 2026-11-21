package com.percyvalmasuku.txagg.query.domain;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.function.BinaryOperator;
import java.util.function.Function;

/**
 * Daily sums bucketed into the periods of a range, one dense series per currency (Epic 4): every
 * aggregate series is built here, so they all cut and fill periods alike.
 */
final class PeriodSums {

    private PeriodSums() {}

    /**
     * The series of one currency: its total and its sum in each period, in period order.
     *
     * @param <T> what is summed
     */
    record Series<T>(String currency, T total, List<T> perPeriod) {}

    /**
     * One series per currency among {@code dailies}, in currency-code order; a period without a
     * daily sum is at {@code zero}.
     *
     * @throws IllegalArgumentException when a daily sum lies outside the periods
     */
    static <D extends Daily, T> List<Series<T>> of(
            List<Period> periods, List<D> dailies, Function<D, T> value, T zero, BinaryOperator<T> plus) {
        Objects.requireNonNull(periods, "periods");
        Map<String, List<T>> byCurrency = new TreeMap<>();
        for (D daily : dailies) {
            List<T> sums = byCurrency.computeIfAbsent(
                    daily.currency(), currency -> new ArrayList<>(Collections.nCopies(periods.size(), zero)));
            int index = indexOf(periods, daily.businessDate());
            sums.set(index, plus.apply(sums.get(index), value.apply(daily)));
        }
        List<Series<T>> series = new ArrayList<>(byCurrency.size());
        byCurrency.forEach((currency, sums) ->
                series.add(new Series<>(currency, sums.stream().reduce(zero, plus), List.copyOf(sums))));
        return series;
    }

    /** Each period paired with its sum, in period order. */
    static <T, R> List<R> pair(List<Period> periods, List<T> sums, BiFunction<Period, T, R> pairing) {
        List<R> paired = new ArrayList<>(periods.size());
        for (int i = 0; i < periods.size(); i++) {
            paired.add(pairing.apply(periods.get(i), sums.get(i)));
        }
        return paired;
    }

    /** Periods are in order and without gaps, so the first one that ends on or after the date holds it. */
    private static int indexOf(List<Period> periods, LocalDate date) {
        int index = 0;
        while (index < periods.size() && periods.get(index).end().isBefore(date)) {
            index++;
        }
        if (index == periods.size() || !periods.get(index).contains(date)) {
            throw new IllegalArgumentException("a daily sum lies outside the range");
        }
        return index;
    }
}
