package com.percyvalmasuku.txagg.query.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class SpendByPeriodTest {

    private static final DateRange ACROSS_THE_YEAR_END =
            new DateRange(LocalDate.parse("2026-12-24"), LocalDate.parse("2027-01-06"));

    static DailySpend daily(String currency, String date, ReadTransaction.Source source, String spend,
            String awaiting) {
        return new DailySpend(currency, LocalDate.parse(date), source,
                new Spend(new BigDecimal(spend), new BigDecimal(awaiting)));
    }

    private static List<String> periods(SpendByPeriod block) {
        return block.periods().stream()
                .map(period -> period.period().start() + ".." + period.period().end() + " "
                        + period.spend().spend().toPlainString() + "/"
                        + period.spend().awaitingCategorisation().toPlainString())
                .toList();
    }

    @Test
    void theWeekHoldingTheThirtyFirstOfDecemberAndTheFirstOfJanuaryIsOnePeriodAndNoDayIsLostOrCountedTwice() {
        List<SpendByPeriod> blocks = SpendByPeriod.of(ACROSS_THE_YEAR_END, Granularity.WEEK, List.of(
                daily("ZAR", "2026-12-24", ReadTransaction.Source.CARD, "1", "0"),
                daily("ZAR", "2026-12-31", ReadTransaction.Source.CARD, "10", "0"),
                daily("ZAR", "2027-01-01", ReadTransaction.Source.EFT, "20", "5"),
                daily("ZAR", "2027-01-06", ReadTransaction.Source.POS, "100", "0")));

        assertThat(blocks).singleElement().satisfies(zar -> {
            assertThat(periods(zar)).containsExactly(
                    "2026-12-24..2026-12-27 1/0",
                    "2026-12-28..2027-01-03 30/5",
                    "2027-01-04..2027-01-06 100/0");
            assertThat(zar.total().spend()).isEqualByComparingTo("131");
            assertThat(zar.total().awaitingCategorisation()).isEqualByComparingTo("5");
        });
    }

    @Test
    void aRangeOfWholeWeeksAcrossTheYearEndHasTwoPeriods() {
        DateRange range = new DateRange(LocalDate.parse("2026-12-28"), LocalDate.parse("2027-01-10"));

        List<SpendByPeriod> blocks = SpendByPeriod.of(range, Granularity.WEEK, List.of(
                daily("ZAR", "2026-12-28", ReadTransaction.Source.CARD, "1", "0"),
                daily("ZAR", "2027-01-03", ReadTransaction.Source.CARD, "2", "0"),
                daily("ZAR", "2027-01-04", ReadTransaction.Source.CARD, "4", "0"),
                daily("ZAR", "2027-01-10", ReadTransaction.Source.CARD, "8", "0")));

        assertThat(periods(blocks.getFirst()))
                .containsExactly("2026-12-28..2027-01-03 3/0", "2027-01-04..2027-01-10 12/0");
    }

    @Test
    void eachCurrencyHasEveryPeriodWithZerosForThoseWithoutSpend() {
        List<SpendByPeriod> blocks = SpendByPeriod.of(ACROSS_THE_YEAR_END, Granularity.MONTH, List.of(
                daily("ZAR", "2026-12-25", ReadTransaction.Source.CARD, "3", "1"),
                daily("USD", "2027-01-02", ReadTransaction.Source.CARD, "0", "2")));

        assertThat(blocks).extracting(SpendByPeriod::currency).containsExactly("USD", "ZAR");
        assertThat(periods(blocks.get(0))).containsExactly("2026-12-24..2026-12-31 0/0", "2027-01-01..2027-01-06 0/2");
        assertThat(periods(blocks.get(1))).containsExactly("2026-12-24..2026-12-31 3/1", "2027-01-01..2027-01-06 0/0");
    }

    @Test
    void noDailySpendGivesNoBlockAndOneOutsideTheRangeIsRefused() {
        assertThat(SpendByPeriod.of(ACROSS_THE_YEAR_END, Granularity.DAY, List.of())).isEmpty();
        List<DailySpend> after = List.of(daily("ZAR", "2027-01-07", ReadTransaction.Source.CARD, "1", "0"));

        assertThatThrownBy(() -> SpendByPeriod.of(ACROSS_THE_YEAR_END, Granularity.DAY, after))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
