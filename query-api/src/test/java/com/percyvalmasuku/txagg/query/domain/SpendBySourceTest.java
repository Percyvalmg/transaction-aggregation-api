package com.percyvalmasuku.txagg.query.domain;

import static com.percyvalmasuku.txagg.query.domain.SpendByPeriodTest.daily;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class SpendBySourceTest {

    @Test
    void eachCurrencyListsItsSourcesInSourceOrderWithTheirSumsAndATotalOfThem() {
        List<SpendBySource> blocks = SpendBySource.of(List.of(
                daily("ZAR", "2026-11-02", ReadTransaction.Source.POS, "5", "0"),
                daily("ZAR", "2026-11-03", ReadTransaction.Source.CARD, "10.5", "1"),
                daily("ZAR", "2026-11-04", ReadTransaction.Source.CARD, "2", "0"),
                daily("ZAR", "2026-11-04", ReadTransaction.Source.CASH_VOUCHER, "0", "7"),
                daily("USD", "2026-11-04", ReadTransaction.Source.EFT, "3", "0")));

        assertThat(blocks).extracting(SpendBySource::currency).containsExactly("USD", "ZAR");
        SpendBySource zar = blocks.get(1);
        assertThat(zar.sources())
                .extracting(source -> source.source() + " " + source.spend().spend().toPlainString() + "/"
                        + source.spend().awaitingCategorisation().toPlainString())
                .containsExactly("CARD 12.5/1", "CASH_VOUCHER 0/7", "POS 5/0");
        assertThat(zar.total().spend()).isEqualByComparingTo("17.5");
        assertThat(zar.total().awaitingCategorisation()).isEqualByComparingTo("8");
        assertThat(blocks.get(0).sources()).extracting(SpendBySource.SourceSpend::source)
                .containsExactly(ReadTransaction.Source.EFT);
    }

    @Test
    void noDailySpendGivesNoBlock() {
        assertThat(SpendBySource.of(List.of())).isEmpty();
    }
}
