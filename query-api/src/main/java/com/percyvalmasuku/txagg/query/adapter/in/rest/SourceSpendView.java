package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import com.percyvalmasuku.txagg.query.domain.SpendBySource;
import io.swagger.v3.oas.annotations.media.Schema;

/** The spend through one source over the range. */
public record SourceSpendView(
        ReadTransaction.Source source,
        @Schema(type = "string", format = "decimal", example = "250.00") String spend,
        @Schema(type = "string", format = "decimal", example = "0.00") String awaitingCategorisation) {

    static SourceSpendView of(SpendBySource.SourceSpend source) {
        return new SourceSpendView(
                source.source(),
                DecimalStrings.of(source.spend().spend()),
                DecimalStrings.of(source.spend().awaitingCategorisation()));
    }
}
