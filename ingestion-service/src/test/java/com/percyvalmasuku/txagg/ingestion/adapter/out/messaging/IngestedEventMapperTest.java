package com.percyvalmasuku.txagg.ingestion.adapter.out.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.contracts.events.CanonicalTransaction;
import com.percyvalmasuku.txagg.contracts.events.Direction;
import com.percyvalmasuku.txagg.contracts.events.Source;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IngestedEventMapperTest {

    private static final UUID EVENT = UUID.fromString("0F8FAD5B-D9CB-469F-A165-70867728950E");
    private static final UUID TRANSACTION = UUID.fromString("7C9E6679-7425-40DE-944B-E07FC1F90AE7");
    private static final UUID CUSTOMER = UUID.fromString("A1B2C3D4-E5F6-4711-8899-AABBCCDDEEFF");

    private static OutboxRow row(String source, String amount, String direction, String mcc, String maskedCardRef) {
        return new OutboxRow(
                42L,
                EVENT,
                Instant.parse("2026-11-16T10:00:00.123456Z"),
                "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01",
                TRANSACTION,
                CUSTOMER,
                source,
                "C-1",
                new BigDecimal(amount),
                "ZAR",
                direction,
                Instant.parse("2026-11-15T22:30:00.999999Z"),
                "Synthetic purchase",
                mcc,
                maskedCardRef);
    }

    @Test
    void cardRowBecomesAnIngestedEventWithEveryCanonicalField() {
        TransactionIngested event = IngestedEventMapper.toEvent(row("CARD", "1234.5", "DEBIT", "0742", "****1234"));
        CanonicalTransaction transaction = event.getTransaction();

        assertThat(event.getEventId()).isEqualTo("0f8fad5b-d9cb-469f-a165-70867728950e");
        assertThat(event.getOccurredAt()).isEqualTo(Instant.parse("2026-11-16T10:00:00.123Z"));
        assertThat(transaction.getTransactionId()).isEqualTo("7c9e6679-7425-40de-944b-e07fc1f90ae7");
        assertThat(transaction.getCustomerId()).isEqualTo("a1b2c3d4-e5f6-4711-8899-aabbccddeeff");
        assertThat(transaction.getSource()).isEqualTo(Source.CARD);
        assertThat(transaction.getSourceTxnId()).isEqualTo("C-1");
        assertThat(transaction.getAmount()).isEqualTo(new BigDecimal("1234.5000"));
        assertThat(transaction.getAmount().scale()).isEqualTo(4);
        assertThat(transaction.getCurrency()).isEqualTo("ZAR");
        assertThat(transaction.getDirection()).isEqualTo(Direction.DEBIT);
        assertThat(transaction.getTransactedAt()).isEqualTo(Instant.parse("2026-11-15T22:30:00.999Z"));
        assertThat(transaction.getDescription()).isEqualTo("Synthetic purchase");
        assertThat(transaction.getMcc()).isEqualTo("0742");
        assertThat(transaction.getMaskedCardRef()).isEqualTo("****1234");
    }

    @Test
    void nonCardRowCarriesNullMccAndCardReference() {
        TransactionIngested event = IngestedEventMapper.toEvent(row("EFT", "10", "CREDIT", null, null));

        assertThat(event.getTransaction().getSource()).isEqualTo(Source.EFT);
        assertThat(event.getTransaction().getDirection()).isEqualTo(Direction.CREDIT);
        assertThat(event.getTransaction().getMcc()).isNull();
        assertThat(event.getTransaction().getMaskedCardRef()).isNull();
        assertThat(event.getTransaction().getAmount()).isEqualTo(new BigDecimal("10.0000"));
    }

    @Test
    void everySourceAndDirectionHasAnAvroSymbol() {
        for (String source : new String[] {"CARD", "EFT", "CASH_VOUCHER", "POS"}) {
            for (String direction : new String[] {"CREDIT", "DEBIT"}) {
                TransactionIngested event = IngestedEventMapper.toEvent(row(source, "1", direction, null, null));
                assertThat(event.getTransaction().getSource().name()).isEqualTo(source);
                assertThat(event.getTransaction().getDirection().name()).isEqualTo(direction);
            }
        }
    }

    @Test
    void keyIsTheCustomerIdAsALowerCaseUuid() {
        assertThat(IngestedEventMapper.key(row("CARD", "1", "DEBIT", null, null)))
                .isEqualTo("a1b2c3d4-e5f6-4711-8899-aabbccddeeff");
    }

    @Test
    void anAmountFinerThanFourDecimalsIsRefusedNotRounded() {
        OutboxRow tooFine = row("CARD", "1.00001", "DEBIT", null, null);

        assertThatThrownBy(() -> IngestedEventMapper.toEvent(tooFine))
                .isInstanceOf(ArithmeticException.class);
    }
}
