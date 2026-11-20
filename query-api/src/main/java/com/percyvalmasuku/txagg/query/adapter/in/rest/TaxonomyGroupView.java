package com.percyvalmasuku.txagg.query.adapter.in.rest;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * A category group of the taxonomy.
 *
 * @param code the stable group code, upper snake case
 * @param name its display name
 * @param categories its categories in display order; never empty
 */
public record TaxonomyGroupView(
        @Schema(example = "OPERATING") String code,
        @Schema(example = "Operating") String name,
        List<TaxonomyCategoryView> categories) {}
