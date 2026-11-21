package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.domain.SpendByCategory;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * The spend of one currency over the range, by group and category. Amounts are decimal strings in
 * that currency; nothing is converted or added across currencies.
 *
 * @param groups the groups with spend in the range, in the taxonomy's display order
 */
public record CurrencySpendView(
        @Schema(example = "ZAR") String currency,
        @Schema(type = "string", format = "decimal", example = "1830.25",
                        description = "Categorised debits in every category but those excluded from spend "
                                + "(Transfers), Uncategorised included; the sum of the group totals.")
                String totalSpend,
        @Schema(type = "string", format = "decimal", example = "120.00",
                        description = "Debits awaiting categorisation; in no group, category or totalSpend.")
                String awaitingCategorisation,
        List<GroupSpendView> groups) {

    static CurrencySpendView of(SpendByCategory block) {
        return new CurrencySpendView(
                block.currency(),
                DecimalStrings.of(block.totalSpend()),
                DecimalStrings.of(block.awaitingCategorisation()),
                block.groups().stream().map(GroupSpendView::of).toList());
    }
}
