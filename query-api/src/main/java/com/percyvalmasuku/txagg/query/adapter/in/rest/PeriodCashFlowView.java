package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.domain.CashFlow;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;

/**
 * The cash flow of one period. {@code start} and {@code end} are business dates, both inclusive; a
 * period cut by the range carries the dates it actually covers.
 */
public record PeriodCashFlowView(
        @Schema(type = "string", format = "date", example = "2026-11-02") LocalDate start,
        @Schema(type = "string", format = "date", example = "2026-11-08") LocalDate end,
        @Schema(type = "string", format = "decimal", example = "250.00") String inflow,
        @Schema(type = "string", format = "decimal", example = "0.00") String outflow,
        @Schema(type = "string", format = "decimal", example = "250.00") String net) {

    static PeriodCashFlowView of(CashFlow.PeriodFlow period) {
        CashFlow.Flow flow = period.flow();
        return new PeriodCashFlowView(
                period.period().start(),
                period.period().end(),
                DecimalStrings.of(flow.inflow()),
                DecimalStrings.of(flow.outflow()),
                DecimalStrings.of(flow.net()));
    }
}
