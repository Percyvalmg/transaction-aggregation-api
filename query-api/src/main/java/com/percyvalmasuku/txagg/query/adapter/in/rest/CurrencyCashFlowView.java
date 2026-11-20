package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.domain.CashFlow;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * The cash flow of one currency over the whole range, and per period. Amounts are decimal strings
 * in that currency; nothing is converted or added across currencies.
 *
 * @param periods every period of the range in order, those without transactions at zero
 */
public record CurrencyCashFlowView(
        @Schema(example = "ZAR") String currency,
        @Schema(type = "string", format = "decimal", example = "1500.00",
                        description = "Credits in the range.")
                String inflow,
        @Schema(type = "string", format = "decimal", example = "1830.25",
                        description = "Debits in the range.")
                String outflow,
        @Schema(type = "string", format = "decimal", example = "-330.25",
                        description = "Inflow minus outflow; negative when more went out than came in.")
                String net,
        List<PeriodCashFlowView> periods) {

    static CurrencyCashFlowView of(CashFlow block) {
        CashFlow.Flow total = block.total();
        return new CurrencyCashFlowView(
                block.currency(),
                DecimalStrings.of(total.inflow()),
                DecimalStrings.of(total.outflow()),
                DecimalStrings.of(total.net()),
                block.periods().stream().map(PeriodCashFlowView::of).toList());
    }
}
