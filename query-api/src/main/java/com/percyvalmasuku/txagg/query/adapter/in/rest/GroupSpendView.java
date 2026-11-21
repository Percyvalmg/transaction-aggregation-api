package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.domain.SpendByCategory;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * The spend of one category group.
 *
 * @param code the taxonomy code of the group
 * @param name its display name
 * @param categories the group's categories with spend in the range, in the taxonomy's display order
 */
public record GroupSpendView(
        @Schema(example = "OPERATING") String code,
        @Schema(example = "Operating") String name,
        @Schema(type = "string", format = "decimal", example = "830.25",
                        description = "The sum of the group's categories.")
                String total,
        List<CategorySpendView> categories) {

    static GroupSpendView of(SpendByCategory.GroupSpend group) {
        return new GroupSpendView(
                group.code(),
                group.name(),
                DecimalStrings.of(group.total()),
                group.categories().stream().map(CategorySpendView::of).toList());
    }
}
