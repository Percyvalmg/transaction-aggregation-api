package com.percyvalmasuku.txagg.query.adapter.in.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.query.adapter.out.persistence.TransactionRow;
import com.percyvalmasuku.txagg.query.domain.CategorisationStatus;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class TransactionViewTest {

    private static final ZoneId JOHANNESBURG = ZoneId.of("Africa/Johannesburg");

    @ParameterizedTest
    @CsvSource({
        "150.0000, 150.00",
        "150, 150.00",
        "12.3456, 12.3456",
        "12.3000, 12.30",
        "12.3450, 12.345",
        "0.0001, 0.0001",
        "1000000.0000, 1000000.00",
        "999999999999999.9999, 999999999999999.9999"
    })
    void amountIsAPlainDecimalStringWithAtLeastTwoDecimals(String amount, String shown) {
        assertThat(TransactionView.of(row(new BigDecimal(amount), Instant.parse("2026-11-16T10:00:00Z"), null),
                        JOHANNESBURG).amount())
                .isEqualTo(shown);
    }

    @Test
    void transactedAtIsShownAtTheBusinessZoneOffset() {
        TransactionView view = TransactionView.of(
                row(BigDecimal.TEN, Instant.parse("2026-11-16T23:30:00Z"), "****1234"), JOHANNESBURG);

        assertThat(view.transactedAt()).isEqualTo("2026-11-17T01:30:00+02:00");
    }

    @Test
    void keepsMicroseconds() {
        TransactionView view = TransactionView.of(
                row(BigDecimal.TEN, Instant.parse("2026-11-16T23:30:00.123456Z"), null), JOHANNESBURG);

        assertThat(view.transactedAt()).isEqualTo("2026-11-17T01:30:00.123456+02:00");
    }

    @Test
    void pendingHasNoCategoryNorGroupAndNullsAreWritten() {
        TransactionView view = TransactionView.of(
                row(BigDecimal.TEN, Instant.parse("2026-11-16T10:00:00Z"), null), JOHANNESBURG);

        JsonNode json = JsonMapper.shared().valueToTree(view);

        assertThat(view.categorisationStatus()).isEqualTo(CategorisationStatus.PENDING);
        assertThat(json.has("category") && json.get("category").isNull()).isTrue();
        assertThat(json.has("group") && json.get("group").isNull()).isTrue();
        assertThat(json.has("maskedCardRef") && json.get("maskedCardRef").isNull()).isTrue();
        assertThat(json.get("amount").isString()).isTrue();
        assertThat(json.get("categorisationStatus").asString()).isEqualTo("PENDING");
    }

    @Test
    void categorisedShowsTheCategoryAndGroupCodesAndNames() {
        ReadTransaction categorised = pending(BigDecimal.TEN, Instant.parse("2026-11-16T10:00:00Z"), null)
                .categorised("RENT_AND_PREMISES", 1);

        TransactionView view = TransactionView.of(
                new TransactionRow(categorised, "Rent & premises", "OPERATING", "Operating"), JOHANNESBURG);

        assertThat(view.categorisationStatus()).isEqualTo(CategorisationStatus.CATEGORISED);
        assertThat(view.category()).isEqualTo(new CategoryView("RENT_AND_PREMISES", "Rent & premises"));
        assertThat(view.group()).isEqualTo(new CategoryView("OPERATING", "Operating"));
    }

    @Test
    void namesAreResolvedExactlyWhenThereIsACategory() {
        ReadTransaction pending = pending(BigDecimal.TEN, Instant.parse("2026-11-16T10:00:00Z"), null);
        ReadTransaction categorised = pending.categorised("UTILITIES", 1);

        assertThatThrownBy(() -> new TransactionRow(pending, "Utilities", "OPERATING", "Operating"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TransactionRow(categorised, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static TransactionRow row(BigDecimal amount, Instant transactedAt, String maskedCardRef) {
        return new TransactionRow(pending(amount, transactedAt, maskedCardRef), null, null, null);
    }

    private static ReadTransaction pending(BigDecimal amount, Instant transactedAt, String maskedCardRef) {
        return ReadTransaction.pending(UUID.randomUUID(), UUID.randomUUID(), ReadTransaction.Source.CARD, "C-1",
                amount, "ZAR", ReadTransaction.Direction.DEBIT, transactedAt, "Synthetic purchase", null,
                maskedCardRef, JOHANNESBURG);
    }
}
