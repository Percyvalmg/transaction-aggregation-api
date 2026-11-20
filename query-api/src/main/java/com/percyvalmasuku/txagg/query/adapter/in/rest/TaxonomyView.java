package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.adapter.out.persistence.TaxonomyQuery;
import java.util.List;

/**
 * The category taxonomy as the API shows it, the same for every customer.
 *
 * @param groups every category group in display order, each with its categories
 */
public record TaxonomyView(List<TaxonomyGroupView> groups) {

    /** The view of {@code groups}, in their order. */
    public static TaxonomyView of(List<TaxonomyQuery.Group> groups) {
        return new TaxonomyView(groups.stream()
                .map(group -> new TaxonomyGroupView(group.code(), group.name(), group.categories().stream()
                        .map(category -> new TaxonomyCategoryView(
                                category.code(), category.name(), category.excludedFromSpend()))
                        .toList()))
                .toList());
    }
}
