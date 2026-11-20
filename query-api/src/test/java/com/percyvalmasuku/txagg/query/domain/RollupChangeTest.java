package com.percyvalmasuku.txagg.query.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RollupChangeTest {

    private static final ZoneId JOHANNESBURG = ZoneId.of("Africa/Johannesburg");

    private static ReadTransaction pending(String amount, ReadTransaction.Direction direction) {
        // 23:30 UTC on the 16th is 01:30 on the 17th in Johannesburg.
        return ReadTransaction.pending(
                UUID.randomUUID(), UUID.randomUUID(), ReadTransaction.Source.EFT, "E-1", new BigDecimal(amount),
                "ZAR", direction, Instant.parse("2026-11-16T23:30:00Z"), "Synthetic payment", null, null,
                JOHANNESBURG);
    }

    @Test
    void aPendingTransactionCountsUnderThePendingMarkerOnItsStoredBusinessDate() {
        ReadTransaction row = pending("10", ReadTransaction.Direction.CREDIT);

        RollupKey key = RollupKey.of(row);

        assertThat(key).isEqualTo(new RollupKey(row.customerId(), java.time.LocalDate.parse("2026-11-17"), "ZAR",
                ReadTransaction.Source.EFT, ReadTransaction.Direction.CREDIT, RollupKey.PENDING));
        assertThat(RollupKey.of(row.categorised("UTILITIES", 1)).category()).isEqualTo("UTILITIES");
    }

    @Test
    void theChangeIsTheRowAfterMinusTheRowBefore() {
        ReadTransaction before = pending("10.5", ReadTransaction.Direction.DEBIT);
        ReadTransaction after = before.categorised("UTILITIES", 1);

        assertThat(RollupChange.between(Optional.empty(), Optional.of(before)).deltas())
                .isEqualTo(Map.of(RollupKey.of(before), new BigDecimal("10.5000")));
        assertThat(RollupChange.between(Optional.of(before), Optional.of(after)).deltas()).isEqualTo(Map.of(
                RollupKey.of(before), new BigDecimal("-10.5000"),
                RollupKey.of(after), new BigDecimal("10.5000")));
    }

    @Test
    void aTransitionThatKeepsKeyAndAmountChangesNoRollup() {
        ReadTransaction row = pending("10", ReadTransaction.Direction.DEBIT).categorised("UTILITIES", 1);

        assertThat(RollupChange.between(Optional.of(row), Optional.of(row.categorised("UTILITIES", 2))).isEmpty())
                .isTrue();
        assertThat(RollupChange.between(Optional.empty(), Optional.empty()).isEmpty()).isTrue();
    }

    @Test
    void deltasAreInOneFixedKeyOrderAndNeverZero() {
        ReadTransaction before = pending("1", ReadTransaction.Direction.DEBIT).categorised("UTILITIES", 1);
        ReadTransaction after = before.categorised("INSURANCE", 2);

        List<RollupKey> keys = List.copyOf(RollupChange.between(Optional.of(before), Optional.of(after))
                .deltas().keySet());
        List<RollupKey> reversed = List.copyOf(RollupChange.between(Optional.of(after), Optional.of(before))
                .deltas().keySet());

        assertThat(keys).isEqualTo(reversed).extracting(RollupKey::category).containsExactly("INSURANCE", "UTILITIES");
        TreeMap<RollupKey, BigDecimal> zero = new TreeMap<>(Map.of(RollupKey.of(before), BigDecimal.ZERO));
        assertThatThrownBy(() -> new RollupChange(zero)).isInstanceOf(IllegalArgumentException.class);
    }
}
