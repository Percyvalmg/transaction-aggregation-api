package com.percyvalmasuku.txagg.query.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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

    @Test
    void categorisedKeepsTheTransactionAndSetsCategoryStatusAndRuleset() {
        ReadTransaction pending = pending("C-1", "x", Instant.parse("2026-11-16T10:00:00Z"));

        ReadTransaction categorised = pending.categorised("UNCATEGORISED", 4);

        assertThat(categorised.status()).isEqualTo(CategorisationStatus.CATEGORISED);
        assertThat(categorised.categoryCode()).isEqualTo("UNCATEGORISED");
        assertThat(categorised.rulesetVersion()).isEqualTo(4);
        assertThat(categorised.categorised("UTILITIES", 5).transactionId()).isEqualTo(pending.transactionId());
        assertThat(new ReadTransaction(pending.transactionId(), pending.customerId(), pending.source(),
                        pending.sourceTxnId(), pending.amount(), pending.currency(), pending.direction(),
                        pending.transactedAt(), pending.businessDate(), pending.description(), pending.mcc(),
                        pending.maskedCardRef(), "UNCATEGORISED", CategorisationStatus.CATEGORISED, 4, null))
                .isEqualTo(categorised);
    }

    @ParameterizedTest
    @ValueSource(strings = {"groceries", "Utilities", "UTILITIES_", "_UTILITIES", "UTIL__ITIES", "1UTILITIES", ""})
    void aCategoryCodeThatIsNotUpperSnakeCaseIsRefused(String code) {
        ReadTransaction pending = pending("C-1", "x", Instant.parse("2026-11-16T10:00:00Z"));

        assertThatThrownBy(() -> pending.categorised(code, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("categoryCode");
    }

    @Test
    void aRulesetVersionBelowOneIsRefusedAndACategorisedTransactionNeedsOne() {
        ReadTransaction pending = pending("C-1", "x", Instant.parse("2026-11-16T10:00:00Z"));

        assertThatThrownBy(() -> pending.categorised("UTILITIES", 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("rulesetVersion");
        assertThatThrownBy(() -> pending.categorised(null, 1)).isInstanceOf(IllegalArgumentException.class);
        UUID id = pending.transactionId();
        UUID customer = pending.customerId();
        BigDecimal amount = pending.amount();
        Instant at = pending.transactedAt();
        LocalDate date = pending.businessDate();
        assertThatThrownBy(() -> new ReadTransaction(id, customer, ReadTransaction.Source.CARD, "C-1", amount, "ZAR",
                        ReadTransaction.Direction.DEBIT, at, date, "x", null, null, "UTILITIES",
                        CategorisationStatus.CATEGORISED, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("rulesetVersion");
    }

    @Test
    void overriddenSetsCodeStatusAndTimeKeepsTheRulesetAndOnlyAnOverriddenRowHasATime() {
        ReadTransaction categorised = pending("C-1", "x", Instant.parse("2026-11-16T10:00:00Z"))
                .categorised("UTILITIES", 3);
        Instant at = Instant.parse("2026-11-21T08:00:00Z");

        ReadTransaction overridden = categorised.overridden("TRANSFERS", at);

        assertThat(overridden.status()).isEqualTo(CategorisationStatus.OVERRIDDEN);
        assertThat(overridden.categoryCode()).isEqualTo("TRANSFERS");
        assertThat(overridden.rulesetVersion()).isEqualTo(3);
        assertThat(overridden.overriddenAt()).isEqualTo(at);
        assertThat(overridden.categorised("UTILITIES", 4).overriddenAt()).isNull();
        assertThatThrownBy(() -> categorised.overridden("TRANSFERS", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> categorised.overridden("transfers", at)).isInstanceOf(IllegalArgumentException.class);
        UUID id = categorised.transactionId();
        UUID customer = categorised.customerId();
        BigDecimal amount = categorised.amount();
        Instant transactedAt = categorised.transactedAt();
        LocalDate date = categorised.businessDate();
        assertThatThrownBy(() -> new ReadTransaction(id, customer, ReadTransaction.Source.CARD, "C-1", amount, "ZAR",
                        ReadTransaction.Direction.DEBIT, transactedAt, date, "x", null, null, "UTILITIES",
                        CategorisationStatus.CATEGORISED, 3, at))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("overriddenAt");
        assertThatThrownBy(() -> new ReadTransaction(id, customer, ReadTransaction.Source.CARD, "C-1", amount, "ZAR",
                        ReadTransaction.Direction.DEBIT, transactedAt, date, "x", null, null, "UTILITIES",
                        CategorisationStatus.OVERRIDDEN, 3, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("overriddenAt");
    }
}
