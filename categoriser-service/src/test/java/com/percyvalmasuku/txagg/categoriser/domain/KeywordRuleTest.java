package com.percyvalmasuku.txagg.categoriser.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class KeywordRuleTest {

    private static final KeywordRule RENT = new KeywordRule("rent", new CategoryCode("RENT_AND_PREMISES"), 1);
    private static final KeywordRule OWN_ACCOUNT = new KeywordRule("own account", new CategoryCode("TRANSFERS"), 2);

    @ParameterizedTest
    @ValueSource(strings = {
        "rent",
        "RENT",
        "Monthly Rent",
        "Mzansi Property | Monthly rent shop lease",
        "rent: March",
        "(rent)",
        "rent-2026",
        "Shop_rent",
        "café rent"
    })
    void matchesTheKeywordAsAWholeWordInAnyCase(String description) {
        assertThat(RENT.matches(description)).as(description).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"parent", "Parent company", "rental", "rents", "rent2", "2rent", "torrent", "éRENT", "", "ren"})
    void doesNotMatchInsideAWord(String description) {
        assertThat(RENT.matches(description)).as(description).isFalse();
    }

    @ParameterizedTest
    @NullSource
    void doesNotMatchAMissingDescription(String description) {
        assertThat(RENT.matches(description)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Own account transfer to savings", "OWN ACCOUNT", "x|own account|y"})
    void matchesAPhraseAsAWhole(String description) {
        assertThat(OWN_ACCOUNT.matches(description)).as(description).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"own accounts", "my own  account", "town account"})
    void doesNotMatchAPhraseApartOrInsideAWord(String description) {
        assertThat(OWN_ACCOUNT.matches(description)).as(description).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", " rent", "rent "})
    void refusesABlankOrPaddedKeyword(String keyword) {
        CategoryCode code = new CategoryCode("RENT_AND_PREMISES");
        assertThatThrownBy(() -> new KeywordRule(keyword, code, 1)).isInstanceOf(IllegalArgumentException.class);
    }
}
