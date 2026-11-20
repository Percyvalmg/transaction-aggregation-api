package com.percyvalmasuku.txagg.contracts;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The taxonomy file is the single definition of the category taxonomy (AD-8): the groups and
 * categories of {@code _bmad-output/specs/spec-transaction-aggregation-api/category-taxonomy.md}, in
 * its order, with codes pinned (they are never renamed), under the rules every service relies on.
 */
class TaxonomyFileTest {

    static final String TAXONOMY = "taxonomy/category-taxonomy.json";

    private static final String UPPER_SNAKE = "[A-Z][A-Z0-9]*(_[A-Z0-9]+)*";

    /** The table of {@code category-taxonomy.md}: group name, then its category names in order. */
    private static final Map<String, List<String>> SPECIFIED = specified();

    private static Map<String, List<String>> specified() {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        groups.put("Income", List.of("Sales revenue", "Other income"));
        groups.put("Cost of sales", List.of("Stock & supplies"));
        groups.put("Operating", List.of("Payroll & wages", "Rent & premises", "Utilities", "Telecoms & internet",
                "Fuel & transport", "Vehicle & equipment", "Software & subscriptions", "Marketing & advertising",
                "Professional services", "Insurance", "Travel & entertainment"));
        groups.put("Financial", List.of("Bank fees & interest", "Loan repayments"));
        groups.put("Statutory", List.of("Tax & levies"));
        groups.put("Movements", List.of("Transfers", "Cash withdrawals & deposits"));
        groups.put("Uncategorised", List.of("Uncategorised"));
        return groups;
    }

    private static List<JsonNode> groups() {
        JsonNode groups = JsonMapper.shared().readTree(SourceDescriptionsTest.read(TAXONOMY)).path("groups");
        assertThat(groups.isArray()).as("groups is an array").isTrue();
        return groups.valueStream().toList();
    }

    private static List<JsonNode> categories() {
        return groups().stream().flatMap(group -> group.path("categories").valueStream()).toList();
    }

    @Test
    void holdsTheSpecifiedGroupsAndCategoriesInOrder() {
        Map<String, List<String>> actual = new LinkedHashMap<>();
        for (JsonNode group : groups()) {
            actual.put(group.path("name").asString(),
                    group.path("categories").valueStream().map(category -> category.path("name").asString())
                            .toList());
        }

        assertThat(actual).containsExactlyEntriesOf(SPECIFIED);
        assertThat(groups()).hasSize(7);
        assertThat(categories()).hasSize(20);
    }

    /** Group code, then its category codes in order. Codes are stable: a rename fails here. */
    private static final Map<String, List<String>> CODES = codes();

    private static Map<String, List<String>> codes() {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        groups.put("INCOME", List.of("SALES_REVENUE", "OTHER_INCOME"));
        groups.put("COST_OF_SALES", List.of("STOCK_AND_SUPPLIES"));
        groups.put("OPERATING", List.of("PAYROLL_AND_WAGES", "RENT_AND_PREMISES", "UTILITIES",
                "TELECOMS_AND_INTERNET", "FUEL_AND_TRANSPORT", "VEHICLE_AND_EQUIPMENT", "SOFTWARE_AND_SUBSCRIPTIONS",
                "MARKETING_AND_ADVERTISING", "PROFESSIONAL_SERVICES", "INSURANCE", "TRAVEL_AND_ENTERTAINMENT"));
        groups.put("FINANCIAL", List.of("BANK_FEES_AND_INTEREST", "LOAN_REPAYMENTS"));
        groups.put("STATUTORY", List.of("TAX_AND_LEVIES"));
        groups.put("MOVEMENTS", List.of("TRANSFERS", "CASH_WITHDRAWALS_AND_DEPOSITS"));
        groups.put("UNCATEGORISED", List.of("UNCATEGORISED"));
        return groups;
    }

    @Test
    void holdsThePinnedCodes() {
        Map<String, List<String>> actual = new LinkedHashMap<>();
        for (JsonNode group : groups()) {
            actual.put(group.path("code").asString(),
                    group.path("categories").valueStream().map(category -> category.path("code").asString())
                            .toList());
        }

        assertThat(actual).containsExactlyEntriesOf(CODES);
    }

    @Test
    void everyEntryHasExactlyItsFieldsWithUniqueUpperSnakeCodes() {
        List<String> groupCodes = new ArrayList<>();
        for (JsonNode group : groups()) {
            assertThat(fieldNames(group)).containsExactly("code", "name", "categories");
            groupCodes.add(group.path("code").asString());
        }
        List<String> categoryCodes = new ArrayList<>();
        for (JsonNode category : categories()) {
            assertThat(fieldNames(category)).containsExactly("code", "name", "excludedFromSpend");
            assertThat(category.path("excludedFromSpend").isBoolean()).as(category.toString()).isTrue();
            assertThat(category.path("name").asString()).isNotBlank();
            categoryCodes.add(category.path("code").asString());
        }

        assertThat(groupCodes).doesNotHaveDuplicates().allMatch(code -> code.matches(UPPER_SNAKE));
        assertThat(categoryCodes).doesNotHaveDuplicates().allMatch(code -> code.matches(UPPER_SNAKE));
    }

    @Test
    void onlyTransfersIsExcludedFromSpend() {
        assertThat(categories().stream()
                        .filter(category -> category.path("excludedFromSpend").asBoolean())
                        .map(category -> category.path("code").asString()))
                .containsExactly("TRANSFERS");
    }

    @Test
    void uncategorisedIsTheOnlyCategoryOfItsGroupAndInNoOtherGroup() {
        Map<String, List<String>> codes = new LinkedHashMap<>();
        for (JsonNode group : groups()) {
            codes.put(group.path("code").asString(),
                    group.path("categories").valueStream().map(category -> category.path("code").asString())
                            .toList());
        }

        assertThat(codes).containsEntry("UNCATEGORISED", List.of("UNCATEGORISED"));
        codes.forEach((group, categories) -> {
            if (!group.equals("UNCATEGORISED")) {
                assertThat(categories).as(group).doesNotContain("UNCATEGORISED").isNotEmpty();
            }
        });
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.propertyNames().forEach(names::add);
        return names;
    }
}
