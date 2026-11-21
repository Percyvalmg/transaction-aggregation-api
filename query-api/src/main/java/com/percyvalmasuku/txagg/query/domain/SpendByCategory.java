package com.percyvalmasuku.txagg.query.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The spend of one currency by category group and category (FR25, FR29): debits that count as
 * spend, and beside them the debits still awaiting categorisation, which are in no group. Each
 * group's total is the sum of its categories, and {@link #totalSpend()} the sum of the groups.
 * Amounts of different currencies are never added together.
 *
 * @param currency ISO 4217 code
 * @param groups the groups with spend, in the display order of the taxonomy
 */
public record SpendByCategory(
        String currency, BigDecimal totalSpend, BigDecimal awaitingCategorisation, List<GroupSpend> groups) {

    public SpendByCategory {
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(totalSpend, "totalSpend");
        Objects.requireNonNull(awaitingCategorisation, "awaitingCategorisation");
        groups = List.copyOf(groups);
    }

    /** One group with spend, and its categories with spend, in display order. */
    public record GroupSpend(String code, String name, BigDecimal total, List<CategorySpend> categories) {

        public GroupSpend {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(total, "total");
            categories = List.copyOf(categories);
        }
    }

    /** One category with spend. */
    public record CategorySpend(String code, String name, BigDecimal total) {

        public CategorySpend {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(total, "total");
        }
    }

    /**
     * The spend and awaiting amount of one currency under one category, or, with every code and
     * name null, the amount awaiting categorisation.
     */
    public record Line(
            String currency,
            String groupCode,
            String groupName,
            String categoryCode,
            String categoryName,
            BigDecimal spend,
            BigDecimal awaiting) {

        public Line {
            Objects.requireNonNull(currency, "currency");
            Objects.requireNonNull(spend, "spend");
            Objects.requireNonNull(awaiting, "awaiting");
        }

        boolean hasSpend() {
            return categoryCode != null && spend.signum() != 0;
        }
    }

    /**
     * One block per currency among {@code lines}, in the order the lines first name each currency;
     * groups and categories in the order of the lines. A category without spend is left out, and so
     * is a group left without a category.
     */
    public static List<SpendByCategory> of(List<Line> lines) {
        Map<String, List<Line>> byCurrency = new LinkedHashMap<>();
        for (Line line : lines) {
            byCurrency.computeIfAbsent(line.currency(), currency -> new ArrayList<>()).add(line);
        }
        List<SpendByCategory> blocks = new ArrayList<>(byCurrency.size());
        byCurrency.forEach((currency, currencyLines) -> blocks.add(block(currency, currencyLines)));
        return blocks;
    }

    private static SpendByCategory block(String currency, List<Line> lines) {
        BigDecimal awaiting = BigDecimal.ZERO;
        Map<String, List<Line>> byGroup = new LinkedHashMap<>();
        for (Line line : lines) {
            awaiting = awaiting.add(line.awaiting());
            if (line.hasSpend()) {
                byGroup.computeIfAbsent(line.groupCode(), code -> new ArrayList<>()).add(line);
            }
        }
        List<GroupSpend> groups = new ArrayList<>(byGroup.size());
        BigDecimal totalSpend = BigDecimal.ZERO;
        for (List<Line> groupLines : byGroup.values()) {
            List<CategorySpend> categories = groupLines.stream()
                    .map(line -> new CategorySpend(line.categoryCode(), line.categoryName(), line.spend()))
                    .toList();
            BigDecimal total = categories.stream().map(CategorySpend::total).reduce(BigDecimal.ZERO, BigDecimal::add);
            Line first = groupLines.getFirst();
            groups.add(new GroupSpend(first.groupCode(), first.groupName(), total, categories));
            totalSpend = totalSpend.add(total);
        }
        return new SpendByCategory(currency, totalSpend, awaiting, groups);
    }
}
