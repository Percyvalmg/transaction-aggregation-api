package com.percyvalmasuku.txagg.query.adapter.in.rest;

import static org.assertj.core.api.Assertions.assertThat;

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

    private static ReadTransaction row(BigDecimal amount, Instant transactedAt, String maskedCardRef) {
        return ReadTransaction.pending(UUID.randomUUID(), UUID.randomUUID(), ReadTransaction.Source.CARD, "C-1",
                amount, "ZAR", ReadTransaction.Direction.DEBIT, transactedAt, "Synthetic purchase", null,
                maskedCardRef, JOHANNESBURG);
    }
}
