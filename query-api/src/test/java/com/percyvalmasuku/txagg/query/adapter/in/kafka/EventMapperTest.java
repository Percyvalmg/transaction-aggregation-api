package com.percyvalmasuku.txagg.query.adapter.in.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.contracts.events.CanonicalTransaction;
import com.percyvalmasuku.txagg.contracts.events.Direction;
import com.percyvalmasuku.txagg.contracts.events.Source;
import com.percyvalmasuku.txagg.contracts.events.TransactionCategorised;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import com.percyvalmasuku.txagg.query.domain.CategorisationStatus;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EventMapperTest {

    private static final ZoneId JOHANNESBURG = ZoneId.of("Africa/Johannesburg");
    private static final String TRANSACTION_ID = "0b6f0c8e-4f0e-4a59-9d55-2a3a8a7e1c01";
    private static final String CUSTOMER_ID = "7d4c2c38-55c1-4f0a-8b0e-6d3c3e9b2a11";

    private static CanonicalTransaction.Builder transaction() {
        return CanonicalTransaction.newBuilder()
                .setTransactionId(TRANSACTION_ID)
                .setCustomerId(CUSTOMER_ID)
                .setSource(Source.CARD)
                .setSourceTxnId("C-1")
                .setAmount(new BigDecimal("1234.5600"))
                .setCurrency("ZAR")
                .setDirection(Direction.DEBIT)
                .setTransactedAt(Instant.parse("2026-11-16T23:30:00Z"))
                .setDescription("Synthetic purchase")
                .setMcc("5411")
                .setMaskedCardRef("****1234");
    }

    private static TransactionIngested event(Consumer<CanonicalTransaction.Builder> change) {
        CanonicalTransaction.Builder transaction = transaction();
        change.accept(transaction);
        // build() validates nothing beyond Avro's own null checks, so invalid values get through, as they
        // could from a producer that is not ingestion-service.
        return TransactionIngested.newBuilder()
                .setEventId("3f1e9c55-0c55-4d2e-9a77-8f6a8d1b3e21")
                .setOccurredAt(Instant.parse("2026-11-16T23:30:01Z"))
                .setTransaction(transaction.build())
                .build();
    }

    private static ReadTransaction map(TransactionIngested event) {
        EventMapper.Mapped mapped = EventMapper.ingested(event, JOHANNESBURG);
        assertThat(mapped.eventId()).isEqualTo(event.getEventId());
        return mapped.transaction();
    }

    private static TransactionCategorised categorised(String categoryCode, int rulesetVersion) {
        return TransactionCategorised.newBuilder()
                .setEventId("5a0d7c1e-2b3c-5d4e-8f6a-7b8c9d0e1f20")
                .setOccurredAt(Instant.parse("2026-11-16T23:30:02Z"))
                .setTransaction(transaction().build())
                .setCategoryCode(categoryCode)
                .setStrategyId("MCC")
                .setRulesetVersion(rulesetVersion)
                .build();
    }

    private static ReadTransaction mapCategorised(TransactionCategorised event) {
        return EventMapper.categorised(event, JOHANNESBURG).transaction();
    }

    @Test
    void categorisedEventBecomesItsEmbeddedTransactionCategorised() {
        TransactionCategorised event = categorised("STOCK_AND_SUPPLIES", 2);
        assertThat(EventMapper.categorised(event, JOHANNESBURG).eventId()).isEqualTo(event.getEventId());
        ReadTransaction row = mapCategorised(event);

        assertThat(row).isEqualTo(map(event(t -> {})).categorised("STOCK_AND_SUPPLIES", 2));
        assertThat(row.status()).isEqualTo(CategorisationStatus.CATEGORISED);
        assertThat(row.businessDate()).isEqualTo(LocalDate.parse("2026-11-17"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"groceries", "Stock & supplies", ""})
    void categorisedEventWithAMalformedCategoryCodeIsInvalid(String code) {
        TransactionCategorised event = categorised(code, 1);

        assertThatThrownBy(() -> mapCategorised(event)).isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("categoryCode");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void categorisedEventWithARulesetVersionBelowOneIsInvalid(int version) {
        TransactionCategorised event = categorised("UTILITIES", version);

        assertThatThrownBy(() -> mapCategorised(event)).isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("rulesetVersion");
    }

    @Test
    void categorisedEventWithoutCodeTransactionOrValidIdsIsInvalid() {
        TransactionCategorised noCode = categorised("UTILITIES", 1);
        noCode.setCategoryCode(null);
        TransactionCategorised noTransaction = categorised("UTILITIES", 1);
        noTransaction.setTransaction(null);
        TransactionCategorised badEventId = categorised("UTILITIES", 1);
        badEventId.setEventId("event-1");
        TransactionCategorised badCustomer = categorised("UTILITIES", 1);
        badCustomer.getTransaction().setCustomerId("customer-1");

        for (TransactionCategorised invalid : new TransactionCategorised[] {
            noCode, noTransaction, badEventId, badCustomer
        }) {
            assertThatThrownBy(() -> mapCategorised(invalid)).isInstanceOf(InvalidEventException.class);
        }
        assertThatThrownBy(() -> mapCategorised(null)).isInstanceOf(InvalidEventException.class);
    }

    @Test
    void aValueOfTheOtherEventTypeIsInvalidNotAClassCastFailure() {
        TransactionCategorised categorised = categorised("UTILITIES", 1);
        TransactionIngested ingested = event(t -> {});

        assertThatThrownBy(() -> EventMapper.ingested(categorised, JOHANNESBURG))
                .isInstanceOf(InvalidEventException.class).hasMessageContaining("TransactionIngested");
        assertThatThrownBy(() -> EventMapper.categorised(ingested, JOHANNESBURG))
                .isInstanceOf(InvalidEventException.class).hasMessageContaining("TransactionCategorised");
    }

    @Test
    void validEventBecomesAPendingTransactionWithItsBusinessDate() {
        ReadTransaction row = map(event(t -> {}));

        assertThat(row.transactionId()).isEqualTo(UUID.fromString(TRANSACTION_ID));
        assertThat(row.customerId()).isEqualTo(UUID.fromString(CUSTOMER_ID));
        assertThat(row.source()).isEqualTo(ReadTransaction.Source.CARD);
        assertThat(row.sourceTxnId()).isEqualTo("C-1");
        assertThat(row.amount()).isEqualTo(new BigDecimal("1234.5600"));
        assertThat(row.currency()).isEqualTo("ZAR");
        assertThat(row.direction()).isEqualTo(ReadTransaction.Direction.DEBIT);
        assertThat(row.transactedAt()).isEqualTo(Instant.parse("2026-11-16T23:30:00Z"));
        assertThat(row.businessDate()).isEqualTo(LocalDate.parse("2026-11-17"));
        assertThat(row.description()).isEqualTo("Synthetic purchase");
        assertThat(row.mcc()).isEqualTo("5411");
        assertThat(row.maskedCardRef()).isEqualTo("****1234");
        assertThat(row.status()).isEqualTo(CategorisationStatus.PENDING);
        assertThat(row.categoryCode()).isNull();
        assertThat(row.rulesetVersion()).isNull();
    }

    @Test
    void cardFieldsMayBeAbsent() {
        ReadTransaction row = map(event(t -> t.setMcc(null).setMaskedCardRef(null).setSource(Source.EFT)));

        assertThat(row.mcc()).isNull();
        assertThat(row.maskedCardRef()).isNull();
        assertThat(row.source()).isEqualTo(ReadTransaction.Source.EFT);
    }

    @Test
    void recordWithNoValueIsInvalid() {
        assertThatThrownBy(() -> map(null)).isInstanceOf(InvalidEventException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.0000", "-1.0000"})
    void amountThatIsNotPositiveIsInvalid(String amount) {
        TransactionIngested event = event(t -> t.setAmount(new BigDecimal(amount)));

        assertThatThrownBy(() -> map(event)).isInstanceOf(InvalidEventException.class).hasMessageContaining("amount");
    }

    @Test
    void amountBeyondNumeric19Scale4IsInvalid() {
        TransactionIngested tooLarge = event(t -> t.setAmount(new BigDecimal("1000000000000000.0000")));
        TransactionIngested tooPrecise = event(t -> t.setAmount(new BigDecimal("1.00001")));

        assertThatThrownBy(() -> map(tooLarge)).isInstanceOf(InvalidEventException.class);
        assertThatThrownBy(() -> map(tooPrecise)).isInstanceOf(InvalidEventException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-uuid", "", "1-1-1-1-1", "0B6F0C8E-4F0E-4A59-9D55-2A3A8A7E1C01"})
    void transactionIdThatIsNotALowerCaseUuidIsInvalid(String id) {
        TransactionIngested event = event(t -> t.setTransactionId(id));

        assertThatThrownBy(() -> map(event)).isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("transactionId");
    }

    @Test
    void customerIdThatIsNotAUuidIsInvalid() {
        TransactionIngested event = event(t -> t.setCustomerId("customer-1"));

        assertThatThrownBy(() -> map(event)).isInstanceOf(InvalidEventException.class).hasMessageContaining("customerId");
    }

    @Test
    void eventIdThatIsNotAUuidIsInvalid() {
        TransactionIngested event = event(t -> {});
        event.setEventId("event-1");

        assertThatThrownBy(() -> map(event)).isInstanceOf(InvalidEventException.class).hasMessageContaining("eventId");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ZA", "ZARR", "zar", "Z4R", ""})
    void currencyThatIsNotThreeUpperCaseLettersIsInvalid(String currency) {
        TransactionIngested event = event(t -> t.setCurrency(currency));

        assertThatThrownBy(() -> map(event)).isInstanceOf(InvalidEventException.class).hasMessageContaining("currency");
    }

    @Test
    void blankSourceTxnIdIsInvalid() {
        TransactionIngested event = event(t -> t.setSourceTxnId(" "));

        assertThatThrownBy(() -> map(event)).isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("sourceTxnId");
    }

    @ParameterizedTest
    @ValueSource(strings = {"541", "54111", "5a11"})
    void mccThatIsNotFourDigitsIsInvalid(String mcc) {
        TransactionIngested event = event(t -> t.setMcc(mcc));

        assertThatThrownBy(() -> map(event)).isInstanceOf(InvalidEventException.class).hasMessageContaining("mcc");
    }

    @ParameterizedTest
    @ValueSource(strings = {"4111111111111111", "***1234", "****12345", "1234"})
    void cardReferenceThatIsNotMaskedIsInvalid(String reference) {
        TransactionIngested event = event(t -> t.setMaskedCardRef(reference));

        assertThatThrownBy(() -> map(event)).isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("maskedCardRef")
                .hasMessageNotContaining(reference);
    }

    @Test
    void nullFieldsAvroLetThroughAreInvalid() {
        TransactionIngested noTransaction = event(t -> {});
        noTransaction.setTransaction(null);
        TransactionIngested noAmount = event(t -> {});
        noAmount.getTransaction().setAmount(null);
        TransactionIngested noDescription = event(t -> {});
        noDescription.getTransaction().setDescription(null);
        TransactionIngested noDirection = event(t -> {});
        noDirection.getTransaction().setDirection(null);

        for (TransactionIngested invalid : new TransactionIngested[] {
            noTransaction, noAmount, noDescription, noDirection
        }) {
            assertThatThrownBy(() -> map(invalid)).isInstanceOf(InvalidEventException.class);
        }
    }

    @Test
    void textWithANulCharacterIsInvalid() {
        TransactionIngested nulDescription = event(t -> t.setDescription("Synthetic\u0000purchase"));
        TransactionIngested nulId = event(t -> t.setSourceTxnId("C-\u00001"));

        assertThatThrownBy(() -> map(nulDescription)).isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("description");
        assertThatThrownBy(() -> map(nulId)).isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("sourceTxnId");
    }

    @ParameterizedTest
    @ValueSource(strings = {"+300000-01-01T00:00:00Z", "-5000-01-01T00:00:00Z"})
    void anInstantTheReadModelCannotHoldIsInvalid(String instant) {
        TransactionIngested event = event(t -> t.setTransactedAt(Instant.parse(instant)));

        assertThatThrownBy(() -> map(event)).isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("transactedAt");
    }
}
