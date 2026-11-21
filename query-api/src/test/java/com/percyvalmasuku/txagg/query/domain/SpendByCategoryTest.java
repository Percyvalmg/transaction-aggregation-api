package com.percyvalmasuku.txagg.query.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class SpendByCategoryTest {

    private static SpendByCategory.Line spend(String currency, String group, String category, String amount) {
        return new SpendByCategory.Line(
                currency, group, group + " name", category, category + " name", new BigDecimal(amount), BigDecimal.ZERO);
    }

    private static SpendByCategory.Line awaiting(String currency, String amount) {
        return new SpendByCategory.Line(currency, null, null, null, null, BigDecimal.ZERO, new BigDecimal(amount));
    }

    @Test
    void groupsSumTheirCategoriesAndTheTotalSumsTheGroupsInTheOrderOfTheLines() {
        List<SpendByCategory> blocks = SpendByCategory.of(List.of(
                spend("ZAR", "COST_OF_SALES", "STOCK_AND_SUPPLIES", "3"),
                spend("ZAR", "OPERATING", "RENT_AND_PREMISES", "5"),
                spend("ZAR", "OPERATING", "UTILITIES", "10.25"),
                awaiting("ZAR", "7")));

        assertThat(blocks).hasSize(1);
        SpendByCategory zar = blocks.getFirst();
        assertThat(zar.currency()).isEqualTo("ZAR");
        assertThat(zar.totalSpend()).isEqualByComparingTo("18.25");
        assertThat(zar.awaitingCategorisation()).isEqualByComparingTo("7");
        assertThat(zar.groups()).extracting(SpendByCategory.GroupSpend::code)
                .containsExactly("COST_OF_SALES", "OPERATING");
        SpendByCategory.GroupSpend operating = zar.groups().get(1);
        assertThat(operating.name()).isEqualTo("OPERATING name");
        assertThat(operating.total()).isEqualByComparingTo("15.25");
        assertThat(operating.categories()).extracting(SpendByCategory.CategorySpend::code)
                .containsExactly("RENT_AND_PREMISES", "UTILITIES");
        assertThat(operating.categories().get(1).total()).isEqualByComparingTo("10.25");
    }

    @Test
    void eachCurrencyHasItsOwnBlockAndNothingIsAddedAcrossCurrencies() {
        List<SpendByCategory> blocks = SpendByCategory.of(List.of(
                spend("USD", "OPERATING", "UTILITIES", "2"),
                awaiting("USD", "1"),
                spend("ZAR", "OPERATING", "UTILITIES", "40")));

        assertThat(blocks).extracting(SpendByCategory::currency).containsExactly("USD", "ZAR");
        assertThat(blocks).extracting(block -> block.totalSpend().toPlainString()).containsExactly("2", "40");
        assertThat(blocks).extracting(block -> block.awaitingCategorisation().toPlainString())
                .containsExactly("1", "0");
    }

    @Test
    void aCurrencyWithOnlyAmountsAwaitingCategorisationHasNoGroupAndZeroSpend() {
        SpendByCategory block = SpendByCategory.of(List.of(awaiting("ZAR", "12.5"))).getFirst();

        assertThat(block.groups()).isEmpty();
        assertThat(block.totalSpend()).isZero();
        assertThat(block.awaitingCategorisation()).isEqualByComparingTo("12.5");
    }

    @Test
    void aCategoryWithoutSpendIsLeftOutAndSoIsAGroupLeftWithoutACategory() {
        SpendByCategory block = SpendByCategory.of(List.of(
                spend("ZAR", "FINANCIAL", "BANK_FEES_AND_INTEREST", "0.0000"),
                spend("ZAR", "OPERATING", "INSURANCE", "0"),
                spend("ZAR", "OPERATING", "UTILITIES", "1"))).getFirst();

        assertThat(block.groups()).extracting(SpendByCategory.GroupSpend::code).containsExactly("OPERATING");
        assertThat(block.groups().getFirst().categories()).extracting(SpendByCategory.CategorySpend::code)
                .containsExactly("UTILITIES");
    }

    @Test
    void noLinesNoBlock() {
        assertThat(SpendByCategory.of(List.of())).isEmpty();
    }
}
