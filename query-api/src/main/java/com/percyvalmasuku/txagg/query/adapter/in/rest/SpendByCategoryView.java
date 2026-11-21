package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.domain.DateRange;
import com.percyvalmasuku.txagg.query.domain.SpendByCategory;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;

/**
 * Spend by category group and category as the API shows it: the range asked for, and one block per
 * currency.
 *
 * @param currencies one block per currency with spend or debits awaiting categorisation in the
 *     range, by currency code; empty when there is none
 */
public record SpendByCategoryView(
        @Schema(type = "string", format = "date", example = "2026-11-01") LocalDate from,
        @Schema(type = "string", format = "date", example = "2026-11-30") LocalDate to,
        @Schema(description = "One block per currency with spend or debits awaiting categorisation in the range,"
                        + " by currency code; amounts of different currencies are never added together. Empty when"
                        + " there is none.")
                List<CurrencySpendView> currencies) {

    /** The view of {@code blocks}, computed over {@code range}. */
    static SpendByCategoryView of(DateRange range, List<SpendByCategory> blocks) {
        return new SpendByCategoryView(
                range.from(), range.to(), blocks.stream().map(CurrencySpendView::of).toList());
    }
}
