package com.percyvalmasuku.txagg.query.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class CashFlowTest {

    private static final DateRange WEEKS = new DateRange(LocalDate.parse("2026-11-04"), LocalDate.parse("2026-11-17"));

    private static DailyTotal total(String currency, String date, ReadTransaction.Direction direction, String amount) {
        return new DailyTotal(currency, LocalDate.parse(date), direction, new BigDecimal(amount));
    }

    @Test
    void eachCurrencyHasItsOwnBlockWithEveryPeriodAndItsTotals() {
        List<CashFlow> blocks = CashFlow.of(WEEKS, Granularity.WEEK, List.of(
                total("ZAR", "2026-11-04", ReadTransaction.Direction.CREDIT, "100"),
                total("ZAR", "2026-11-08", ReadTransaction.Direction.DEBIT, "30.5"),
                total("ZAR", "2026-11-17", ReadTransaction.Direction.DEBIT, "200"),
                total("USD", "2026-11-10", ReadTransaction.Direction.CREDIT, "7")));

        assertThat(blocks).extracting(CashFlow::currency).containsExactly("USD", "ZAR");
        CashFlow zar = blocks.get(1);
        assertThat(zar.periods()).extracting(period -> period.period().start().toString())
                .containsExactly("2026-11-04", "2026-11-09", "2026-11-16");
        assertThat(zar.periods()).extracting(period -> period.flow().net().stripTrailingZeros().toPlainString())
                .containsExactly("69.5", "0", "-200");
        assertThat(zar.total().inflow()).isEqualByComparingTo("100");
        assertThat(zar.total().outflow()).isEqualByComparingTo("230.5");
        assertThat(zar.total().net()).isEqualByComparingTo("-130.5");
        CashFlow usd = blocks.get(0);
        assertThat(usd.periods()).extracting(period -> period.flow().inflow().toPlainString())
                .containsExactly("0", "7", "0");
    }

    @Test
    void noTotalsGiveNoBlock() {
        assertThat(CashFlow.of(WEEKS, Granularity.DAY, List.of())).isEmpty();
    }

    @Test
    void aTotalOutsideTheRangeIsRefused() {
        List<DailyTotal> before = List.of(total("ZAR", "2026-11-03", ReadTransaction.Direction.CREDIT, "1"));
        List<DailyTotal> after = List.of(total("ZAR", "2026-11-18", ReadTransaction.Direction.CREDIT, "1"));

        assertThatThrownBy(() -> CashFlow.of(WEEKS, Granularity.MONTH, before))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CashFlow.of(WEEKS, Granularity.MONTH, after))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
