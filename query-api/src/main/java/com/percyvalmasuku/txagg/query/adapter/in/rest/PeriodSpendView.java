package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.domain.SpendByPeriod;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;

/**
 * The spend of one period. {@code start} and {@code end} are business dates, both inclusive; a
 * period cut by the range carries the dates it actually covers.
 */
public record PeriodSpendView(
        @Schema(type = "string", format = "date", example = "2026-11-02") LocalDate start,
        @Schema(type = "string", format = "date", example = "2026-11-08") LocalDate end,
        @Schema(type = "string", format = "decimal", example = "250.00") String spend,
        @Schema(type = "string", format = "decimal", example = "0.00") String awaitingCategorisation) {

    static PeriodSpendView of(SpendByPeriod.PeriodSpend period) {
        return new PeriodSpendView(
                period.period().start(),
                period.period().end(),
                DecimalStrings.of(period.spend().spend()),
                DecimalStrings.of(period.spend().awaitingCategorisation()));
    }
}
