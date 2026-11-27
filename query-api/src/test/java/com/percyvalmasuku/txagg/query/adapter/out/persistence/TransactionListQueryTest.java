package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TransactionListQueryTest {

    @Test
    void noSearchIsNoPattern() {
        assertThat(TransactionListQuery.containsPattern(null)).isNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
        "woolworths | %woolworths%",
        "\" a b \"  | \"% a b %\"",
        "0%         | %0\\%%",
        "f_1        | %f\\_1%",
        "a\\b       | %a\\\\b%",
        "\\%        | %\\\\\\%%",
        "%_\\       | %\\%\\_\\\\%"
    })
    void theTextIsBetweenWildcardsWithItsOwnWildcardsAndEscapeEscaped(String text, String pattern) {
        assertThat(TransactionListQuery.containsPattern(text)).isEqualTo(pattern);
    }
}
