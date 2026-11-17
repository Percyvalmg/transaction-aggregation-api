package com.percyvalmasuku.txagg.query.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReadTransactionTest {

    private static final ZoneId JOHANNESBURG = ZoneId.of("Africa/Johannesburg");

    private static ReadTransaction pending(String sourceTxnId, String description, Instant transactedAt) {
        return ReadTransaction.pending(
                UUID.randomUUID(), UUID.randomUUID(), ReadTransaction.Source.CARD, sourceTxnId,
                new BigDecimal("4321.9876"), "ZAR", ReadTransaction.Direction.DEBIT, transactedAt,
                description, "5411", "****9876", JOHANNESBURG);
    }

    @Test
    void toStringNeverPrintsTheDescriptionAmountOrCardReference() {
        String printed = pending("C-1", "Secret pharmacy visit", Instant.parse("2026-11-16T10:00:00Z")).toString();

        assertThat(printed).doesNotContain("Secret pharmacy visit", "****9876", "4321.9876");
    }

    @Test
    void theEdgesOfWhatPostgresqlCanHoldAreAccepted() {
        assertThat(pending("C-1", "x", ReadTransaction.EARLIEST).transactedAt()).isEqualTo(ReadTransaction.EARLIEST);
        assertThat(pending("C-1", "x", ReadTransaction.LATEST).transactedAt()).isEqualTo(ReadTransaction.LATEST);
    }

    @Test
    void anInstantJustOutsideTheRangeIsRefused() {
        Instant before = ReadTransaction.EARLIEST.minusNanos(1000);
        Instant after = ReadTransaction.LATEST.plusNanos(1000);

        assertThatThrownBy(() -> pending("C-1", "x", before)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> pending("C-1", "x", after)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aNulCharacterIsRefusedInTheIdAndTheDescription() {
        Instant now = Instant.parse("2026-11-16T10:00:00Z");

        assertThatThrownBy(() -> pending("C-\u00001", "x", now)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> pending("C-1", "x\u0000", now)).isInstanceOf(IllegalArgumentException.class);
    }
}
