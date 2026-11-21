package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.domain.SpendBySource;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * The spend of one currency over the range, and per source. Amounts are decimal strings in that
 * currency.
 *
 * @param sources each source with spend or debits awaiting categorisation in the range, in the
 *     order CARD, EFT, CASH_VOUCHER, POS
 */
public record CurrencySpendBySourceView(
        @Schema(example = "ZAR") String currency,
        @Schema(type = "string", format = "decimal", example = "1830.25",
                        description = "Spend in the range: the sum of the sources' spend.")
                String totalSpend,
        @Schema(type = "string", format = "decimal", example = "120.00",
                        description = "Debits in the range still awaiting categorisation; in no spend figure.")
                String awaitingCategorisation,
        List<SourceSpendView> sources) {

    static CurrencySpendBySourceView of(SpendBySource block) {
        return new CurrencySpendBySourceView(
                block.currency(),
                DecimalStrings.of(block.total().spend()),
                DecimalStrings.of(block.total().awaitingCategorisation()),
                block.sources().stream().map(SourceSpendView::of).toList());
    }
}
