package com.percyvalmasuku.txagg.categoriser.adapter.in.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.categoriser.domain.Categorisation;
import com.percyvalmasuku.txagg.categoriser.domain.CategoryCode;
import com.percyvalmasuku.txagg.categoriser.domain.StrategyId;
import com.percyvalmasuku.txagg.categoriser.domain.TransactionToCategorise;
import com.percyvalmasuku.txagg.contracts.events.TransactionCategorised;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What the rules read of an ingested event, and the categorised event built from it. */
class IngestedEventsTest {

    private static TransactionIngested valid() {
        return TransactionIngestedListenerTest.ingested("0742", "Paws Vet Clinic");
    }

    private static void assertInvalid(Consumer<TransactionIngested> breakIt, String message) {
        TransactionIngested event = valid();
        breakIt.accept(event);

        assertThatThrownBy(() -> IngestedEvents.toCategorise(event))
                .isInstanceOf(InvalidEventException.class)
                .hasMessage(message);
    }

    @Test
    void theRulesReadTheCustomerMccAndDescriptionOnly() {
        TransactionIngested event = valid();

        TransactionToCategorise read = IngestedEvents.toCategorise(event);

        assertThat(read).isEqualTo(new TransactionToCategorise(
                UUID.fromString(event.getTransaction().getCustomerId()), "0742", "Paws Vet Clinic"));
    }

    @Test
    void aRecordWithoutAValueOrATransactionIsInvalid() {
        assertThatThrownBy(() -> IngestedEvents.toCategorise(null))
                .isInstanceOf(InvalidEventException.class)
                .hasMessage("record has no value");
        assertInvalid(event -> event.setTransaction(null), "event has no transaction");
    }

    @Test
    void aValueOfAnotherSchemaIsInvalidNotRetried() {
        Object transactionOnly = valid().getTransaction();

        assertThatThrownBy(() -> IngestedEvents.toCategorise(transactionOnly))
                .isInstanceOf(InvalidEventException.class)
                .hasMessage("value is not a TransactionIngested event");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not-a-uuid", "1-2-3-4-5", "6F9619FF-8B86-D011-B42D-00C04FC964FF"})
    void everyIdMustBeALowerCaseUuid(String id) {
        assertInvalid(event -> event.setEventId(id), "eventId is not a lower-case UUID");
        assertInvalid(event -> event.getTransaction().setTransactionId(id), "transactionId is not a lower-case UUID");
        assertInvalid(event -> event.getTransaction().setCustomerId(id), "customerId is not a lower-case UUID");
    }

    @Test
    void aMissingIdIsInvalid() {
        assertInvalid(event -> event.setEventId(null), "eventId is not a lower-case UUID");
    }

    @Test
    void theCategorisedEventIdDependsOnTheIngestedEventAndTheRulesetVersionOnly() {
        TransactionIngested event = valid();
        Instant at = Instant.parse("2026-11-20T10:00:00Z");
        Categorisation v1 = new Categorisation(new CategoryCode("PROFESSIONAL_SERVICES"), StrategyId.MCC, 1);
        Categorisation v2 = new Categorisation(new CategoryCode("PROFESSIONAL_SERVICES"), StrategyId.MCC, 2);

        TransactionCategorised first = IngestedEvents.categorised(event, v1, at);
        TransactionCategorised later = IngestedEvents.categorised(event, v1, at.plusSeconds(60));
        TransactionCategorised newRules = IngestedEvents.categorised(event, v2, at);
        TransactionCategorised other = IngestedEvents.categorised(valid(), v1, at);

        assertThat(later.getEventId()).isEqualTo(first.getEventId());
        assertThat(newRules.getEventId()).isNotEqualTo(first.getEventId());
        assertThat(other.getEventId()).isNotEqualTo(first.getEventId());
        assertThat(first.getTransaction()).isSameAs(event.getTransaction());
    }
}
