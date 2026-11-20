package com.percyvalmasuku.txagg.query.adapter.in.rest;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A category of the taxonomy.
 *
 * @param code the stable category code, upper snake case; the value transactions and overrides carry
 * @param name its display name
 * @param excludedFromSpend true when the category counts toward no spend total (only {@code TRANSFERS})
 */
public record TaxonomyCategoryView(
        @Schema(example = "RENT_AND_PREMISES") String code,
        @Schema(example = "Rent & premises") String name,
        boolean excludedFromSpend) {}
