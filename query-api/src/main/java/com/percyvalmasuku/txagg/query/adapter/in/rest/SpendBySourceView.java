package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.domain.DateRange;
import com.percyvalmasuku.txagg.query.domain.SpendBySource;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;

/** Spend by source as the API shows it: the range asked for, and one block per currency. */
public record SpendBySourceView(
        @Schema(type = "string", format = "date", example = "2026-11-01") LocalDate from,
        @Schema(type = "string", format = "date", example = "2026-11-30") LocalDate to,
        @Schema(description = "One block per currency with spend or debits awaiting categorisation in the range,"
                        + " by currency code; amounts of different currencies are never added together. Empty"
                        + " when there is none.")
                List<CurrencySpendBySourceView> currencies) {

    static SpendBySourceView of(DateRange range, List<SpendBySource> blocks) {
        return new SpendBySourceView(
                range.from(), range.to(), blocks.stream().map(CurrencySpendBySourceView::of).toList());
    }
}
