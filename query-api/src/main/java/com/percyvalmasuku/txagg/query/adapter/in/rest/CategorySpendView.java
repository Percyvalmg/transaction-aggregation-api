package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.domain.SpendByCategory;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The spend of one category, never zero: a category without spend in the range is not listed.
 *
 * @param code the taxonomy code of the category
 * @param name its display name
 */
public record CategorySpendView(
        @Schema(example = "UTILITIES") String code,
        @Schema(example = "Utilities") String name,
        @Schema(type = "string", format = "decimal", example = "530.25") String total) {

    static CategorySpendView of(SpendByCategory.CategorySpend category) {
        return new CategorySpendView(category.code(), category.name(), DecimalStrings.of(category.total()));
    }
}
