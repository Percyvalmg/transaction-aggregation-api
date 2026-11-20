package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.domain.CashFlow;
import com.percyvalmasuku.txagg.query.domain.DateRange;
import com.percyvalmasuku.txagg.query.domain.Granularity;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

/**
 * Cash flow as the API shows it: the range asked for, and one block per currency.
 *
 * @param currencies one block per currency with a transaction in the range, by currency code; empty
 *     when there is none
 */
public record CashFlowView(
        @Schema(type = "string", format = "date", example = "2026-11-01") LocalDate from,
        @Schema(type = "string", format = "date", example = "2026-11-30") LocalDate to,
        @Schema(allowableValues = {"day", "week", "month"}) String granularity,
        @Schema(description = "One block per currency with a transaction in the range, by currency code;"
                        + " amounts of different currencies are never added together. Empty when there is none.")
                List<CurrencyCashFlowView> currencies) {

    /** The view of {@code blocks}, computed over {@code range} at {@code granularity}. */
    static CashFlowView of(DateRange range, Granularity granularity, List<CashFlow> blocks) {
        return new CashFlowView(
                range.from(),
                range.to(),
                granularity.name().toLowerCase(Locale.ROOT),
                blocks.stream().map(CurrencyCashFlowView::of).toList());
    }
}
