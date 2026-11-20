package com.percyvalmasuku.txagg.query.adapter.in.rest;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DecimalStringsTest {

    @ParameterizedTest
    @CsvSource({
        "150.0000, 150.00",
        "12.3456, 12.3456",
        "-30.5000, -30.50",
        "0.0000, 0.00",
        "0E-4, 0.00",
        "1E+3, 1000.00",
        "999999999999999.9999, 999999999999999.9999"
    })
    void writesAtLeastTwoDecimalsAndNeverAnExponent(String amount, String written) {
        assertThat(DecimalStrings.of(new BigDecimal(amount))).isEqualTo(written);
    }
}
