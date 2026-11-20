package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.adapter.out.persistence.TaxonomyQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The category taxonomy (FR41): the groups and categories a transaction can be categorised as,
 * with their codes. It is the same for every customer; a token is still required.
 */
@RestController
@Tag(name = "Categories")
public class CategoriesController {

    private final TaxonomyQuery query;

    public CategoriesController(TaxonomyQuery query) {
        this.query = query;
    }

    @Operation(
            operationId = "listCategories",
            summary = "List the category taxonomy",
            description = "Every category group with its categories, in display order. Codes are stable and are "
                    + "what transactions carry; only TRANSFERS is excluded from spend totals, and UNCATEGORISED "
                    + "means that no rule matched.")
    @GetMapping(path = "/categories", version = "1", produces = MediaType.APPLICATION_JSON_VALUE)
    public TaxonomyView list() {
        return TaxonomyView.of(query.groups());
    }
}
