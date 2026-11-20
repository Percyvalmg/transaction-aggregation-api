package com.percyvalmasuku.txagg.categoriser.adapter.in.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.percyvalmasuku.txagg.categoriser.domain.CategorisationChain;
import com.percyvalmasuku.txagg.categoriser.domain.CategoryCode;
import com.percyvalmasuku.txagg.categoriser.domain.KeywordRule;
import com.percyvalmasuku.txagg.categoriser.domain.KeywordStrategy;
import com.percyvalmasuku.txagg.categoriser.domain.MccStrategy;
import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.contracts.events.CanonicalTransaction;
import com.percyvalmasuku.txagg.contracts.events.Direction;
import com.percyvalmasuku.txagg.contracts.events.Source;
import com.percyvalmasuku.txagg.contracts.events.TransactionCategorised;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.support.SendResult;

/** One categorised event per ingested event, sent and acknowledged before the handler returns. */
@ExtendWith(OutputCaptureExtension.class)
class TransactionIngestedListenerTest {

    private static final Instant NOW = Instant.parse("2026-11-20T09:15:00.123Z");
    private static final String DESCRIPTION = "Mzansi Property | Monthly RENT";

    private final CategorisationChain chain = new CategorisationChain(List.of(
                    new MccStrategy(Map.of("4814", new CategoryCode("TELECOMS_AND_INTERNET"))),
                    new KeywordStrategy(List.of(new KeywordRule("rent", new CategoryCode("RENT_AND_PREMISES"), 10)))),
            4);

    @SuppressWarnings("unchecked")
    private final KafkaOperations<String, TransactionCategorised> producer = mock(KafkaOperations.class);

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private final TransactionIngestedListener listener = new TransactionIngestedListener(
            chain, producer, Duration.ofSeconds(1), Clock.fixed(NOW, ZoneOffset.UTC), meters);

    static TransactionIngested ingested(String mcc, String description) {
        return TransactionIngested.newBuilder()
                .setEventId(UUID.randomUUID().toString())
                .setOccurredAt(Instant.parse("2026-11-20T09:00:00Z"))
                .setTransaction(CanonicalTransaction.newBuilder()
                        .setTransactionId(UUID.randomUUID().toString())
                        .setCustomerId(UUID.randomUUID().toString())
                        .setSource(mcc == null ? Source.EFT : Source.CARD)
                        .setSourceTxnId("S-1")
                        .setAmount(new BigDecimal("950.0000"))
                        .setCurrency("ZAR")
                        .setDirection(Direction.DEBIT)
                        .setTransactedAt(Instant.parse("2026-11-19T12:00:00Z"))
                        .setDescription(description)
                        .setMcc(mcc)
                        .setMaskedCardRef(mcc == null ? null : "****4321")
                        .build())
                .build();
    }

    private static ConsumerRecord<String, TransactionIngested> consumed(TransactionIngested event) {
        return new ConsumerRecord<>(Topics.TRANSACTION_INGESTED, 1, 42L, event.getTransaction().getCustomerId(), event);
    }

    private void acknowledged() {
        when(producer.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
    }

    private TransactionCategorised sent() {
        ArgumentCaptor<TransactionCategorised> event = ArgumentCaptor.forClass(TransactionCategorised.class);
        verify(producer).send(eq(Topics.TRANSACTION_CATEGORISED), anyString(), event.capture());
        return event.getValue();
    }

    @ParameterizedTest(name = "mcc {0}, \"{1}\" -> {2} by {3}")
    @CsvSource(nullValues = "null", value = {
        "4814, Lekker Telecoms,               TELECOMS_AND_INTERNET, MCC",
        "null, Mzansi Property | Monthly RENT, RENT_AND_PREMISES,     KEYWORD",
        "null, Synthetic purchase,            UNCATEGORISED,         FALLBACK",
        "5945, Monthly rent,                  UNCATEGORISED,         FALLBACK"
    })
    void publishesOneEventKeyedByTheCustomerWithTheConsumedTransactionUnmodified(
            String mcc, String description, String category, String strategy) throws Exception {
        acknowledged();
        TransactionIngested event = ingested(mcc, description);
        CanonicalTransaction copy = CanonicalTransaction.newBuilder(event.getTransaction()).build();

        listener.on(consumed(event));

        TransactionCategorised published = sent();
        verify(producer, times(1)).send(Topics.TRANSACTION_CATEGORISED, copy.getCustomerId(), published);
        assertThat(published.getTransaction()).isEqualTo(copy);
        assertThat(published.getCategoryCode()).isEqualTo(category);
        assertThat(published.getStrategyId()).isEqualTo(strategy);
        assertThat(published.getRulesetVersion()).isEqualTo(4);
        assertThat(published.getOccurredAt()).isEqualTo(NOW);
        assertThat(UUID.fromString(published.getEventId())).hasToString(published.getEventId());
        assertThat(meters.counter(TransactionIngestedListener.OUTCOMES, "strategy", strategy).count()).isEqualTo(1);
    }

    @Test
    void theSameEventTwiceGivesTheSameCategorisationAndEventId() throws Exception {
        acknowledged();
        TransactionIngested event = ingested(null, DESCRIPTION);

        listener.on(consumed(event));
        listener.on(consumed(event));

        ArgumentCaptor<TransactionCategorised> events = ArgumentCaptor.forClass(TransactionCategorised.class);
        verify(producer, times(2)).send(eq(Topics.TRANSACTION_CATEGORISED), anyString(), events.capture());
        TransactionCategorised first = events.getAllValues().getFirst();
        TransactionCategorised second = events.getAllValues().getLast();
        assertThat(second.getEventId()).isEqualTo(first.getEventId()).isNotEqualTo(event.getEventId());
        assertThat(List.of(second.getCategoryCode(), second.getStrategyId(), second.getRulesetVersion()))
                .isEqualTo(List.of(first.getCategoryCode(), first.getStrategyId(), first.getRulesetVersion()));
    }

    @Test
    void anUnacknowledgedProduceFailsTheRecordSoItIsRetried() {
        when(producer.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker gone")));
        TransactionIngested event = ingested("4814", "Lekker Telecoms");

        ConsumerRecord<String, TransactionIngested> incoming = consumed(event);
        assertThatThrownBy(() -> listener.on(incoming)).isInstanceOf(ExecutionException.class);
        assertThat(meters.find(TransactionIngestedListener.OUTCOMES).counter()).isNull();
    }

    @Test
    void anAcknowledgementThatNeverComesTimesOut() {
        when(producer.send(anyString(), anyString(), any())).thenReturn(new CompletableFuture<>());
        TransactionIngested event = ingested("4814", "Lekker Telecoms");

        ConsumerRecord<String, TransactionIngested> incoming = consumed(event);
        assertThatThrownBy(() -> listener.on(incoming)).isInstanceOf(TimeoutException.class);
    }

    @Test
    void anInvalidEventIsRefusedBeforeAnythingIsSent() {
        TransactionIngested event = ingested(null, DESCRIPTION);
        event.getTransaction().setCustomerId("NOT-A-UUID");

        ConsumerRecord<String, TransactionIngested> incoming = consumed(event);
        assertThatThrownBy(() -> listener.on(incoming)).isInstanceOf(InvalidEventException.class);
        verify(producer, never()).send(anyString(), anyString(), any());
    }

    @Test
    void logsCarryIdsSourceAndCategoryButNeverTheDescription(CapturedOutput output) throws Exception {
        acknowledged();
        TransactionIngested event = ingested(null, DESCRIPTION);

        listener.on(consumed(event));

        assertThat(output.getAll())
                .contains("TransactionCategorised published", event.getTransaction().getTransactionId(),
                        "RENT_AND_PREMISES")
                .doesNotContain("Mzansi", "Monthly");
    }
}
