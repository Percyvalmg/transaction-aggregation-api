package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.domain.DateRange;
import com.percyvalmasuku.txagg.query.domain.Granularity;
import com.percyvalmasuku.txagg.query.domain.SpendByPeriod;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

/** Spend by period as the API shows it: the range asked for, and one block per currency. */
public record SpendByPeriodView(
        @Schema(type = "string", format = "date", example = "2026-11-01") LocalDate from,
        @Schema(type = "string", format = "date", example = "2026-11-30") LocalDate to,
        @Schema(allowableValues = {"day", "week", "month"}) String granularity,
        @Schema(description = "One block per currency with spend or debits awaiting categorisation in the range,"
                        + " by currency code; amounts of different currencies are never added together. Empty"
                        + " when there is none.")
                List<CurrencySpendByPeriodView> currencies) {

    static SpendByPeriodView of(DateRange range, Granularity granularity, List<SpendByPeriod> blocks) {
        return new SpendByPeriodView(
                range.from(),
                range.to(),
                granularity.name().toLowerCase(Locale.ROOT),
                blocks.stream().map(CurrencySpendByPeriodView::of).toList());
    }
}
