package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.domain.SpendByPeriod;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * The spend of one currency over the whole range, and per period. Amounts are decimal strings in
 * that currency.
 *
 * @param periods every period of the range in order, those without spend at zero
 */
public record CurrencySpendByPeriodView(
        @Schema(example = "ZAR") String currency,
        @Schema(type = "string", format = "decimal", example = "1830.25",
                        description = "Spend in the range: the sum of the periods' spend.")
                String totalSpend,
        @Schema(type = "string", format = "decimal", example = "120.00",
                        description = "Debits in the range still awaiting categorisation; in no spend figure.")
                String awaitingCategorisation,
        List<PeriodSpendView> periods) {

    static CurrencySpendByPeriodView of(SpendByPeriod block) {
        return new CurrencySpendByPeriodView(
                block.currency(),
                DecimalStrings.of(block.total().spend()),
                DecimalStrings.of(block.total().awaitingCategorisation()),
                block.periods().stream().map(PeriodSpendView::of).toList());
    }
}
