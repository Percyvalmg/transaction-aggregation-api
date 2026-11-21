package com.percyvalmasuku.txagg.query.adapter.in.rest;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The body of {@code PUT /transactions/{id}/category}, as the API description shows it. The
 * controller reads the JSON itself, so a code that is not a JSON string is refused rather than
 * coerced; any other member, such as a customer id, is ignored (AD-10).
 *
 * @param categoryCode a code of {@code GET /categories}
 */
@Schema(description = "The category I choose for the transaction.")
public record CategoryOverrideRequest(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 1, example = "INSURANCE",
                description = "A category code of GET /categories, TRANSFERS and UNCATEGORISED included.")
                String categoryCode) {}
