package com.percyvalmasuku.txagg.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.ingestion.adapter.out.source.card.CardSourceSettings;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.card.CardTransactionSource;
import com.percyvalmasuku.txagg.ingestion.application.SourcePage;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalCandidate;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalTransaction;
import com.percyvalmasuku.txagg.ingestion.domain.Normalisation;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

/**
 * The card adapter's contract test: the adapter against the packaged {@code mock-sources} image,
 * with no stub in between. Every record the mock serves must normalise.
 */
// The seed is read before anything is emitted.
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class CardSourceContractIT {

    /** {@code CardMock.SEED_RECORDS_PER_CUSTOMER}. */
    private static final int SEED_RECORDS = 25;

    private static MockSources mock;
    private static CardTransactionSource adapter;

    @BeforeAll
    static void start() {
        mock = MockSources.start();
        adapter = new CardTransactionSource(
                new CardSourceSettings(mock.baseUrl(), Duration.ofSeconds(2), Duration.ofSeconds(5)));
    }

    @AfterAll
    static void stop() {
        if (adapter != null) {
            adapter.close();
        }
        if (mock != null) {
            mock.close();
        }
    }

    /** Pages read to the end from {@code cursor}, and the cursor reached. */
    private record Read(List<CanonicalCandidate> candidates, Optional<String> cursor) {}

    private static Read readToTheEnd(UUID customer, Optional<String> from) {
        List<CanonicalCandidate> candidates = new ArrayList<>();
        Optional<String> cursor = from;
        while (true) {
            SourcePage page = adapter.fetchPage(customer, cursor);
            if (page.isEmpty()) {
                return new Read(candidates, cursor);
            }
            assertThat(page.nextCursor()).isNotEqualTo(cursor);
            candidates.addAll(page.candidates());
            cursor = page.nextCursor();
        }
    }

    private static List<CanonicalTransaction> accepted(List<CanonicalCandidate> candidates, UUID customer) {
        List<CanonicalTransaction> accepted = new ArrayList<>();
        for (CanonicalCandidate candidate : candidates) {
            Normalisation result = candidate.normalise(Source.CARD, customer);
            assertThat(result).as("record %s", candidate.sourceTxnId()).isInstanceOf(Normalisation.Accepted.class);
            accepted.add(((Normalisation.Accepted) result).transaction());
        }
        return accepted;
    }

    @Test
    @Order(1)
    void everyDemoCustomersRecordsAreReadToTheEndAndAllNormalise() {
        List<UUID> customers = MockSources.demoCustomers();
        assertThat(customers).hasSize(3);
        Set<String> seen = new HashSet<>();

        for (UUID customer : customers) {
            Read read = readToTheEnd(customer, Optional.empty());

            assertThat(read.candidates()).hasSize(SEED_RECORDS);
            assertThat(read.cursor()).contains("0:" + SEED_RECORDS);
            List<CanonicalTransaction> transactions = accepted(read.candidates(), customer);
            assertThat(transactions).allSatisfy(transaction -> {
                assertThat(transaction.maskedCardRef()).matches("^\\*{4}[0-9]{4}$");
                assertThat(transaction.mcc()).matches("^[0-9]{4}$");
                assertThat(transaction.amount().signum()).isPositive();
                assertThat(transaction.currency()).isEqualTo("ZAR");
            });
            transactions.forEach(transaction -> assertThat(seen.add(transaction.sourceTxnId()))
                    .as("transaction id %s appears once across customers", transaction.sourceTxnId())
                    .isTrue());
        }
    }

    @Test
    @Order(2)
    void recordsEmittedAfterAReadAreExactlyWhatTheStoredCursorReturns() {
        UUID customer = MockSources.demoCustomers().getLast();
        Read before = readToTheEnd(customer, Optional.empty());

        List<String> emitted = mock.emit("CARD", customer, 3);
        Read after = readToTheEnd(customer, before.cursor());

        assertThat(after.candidates()).extracting(CanonicalCandidate::sourceTxnId).containsExactlyElementsOf(emitted);
        accepted(after.candidates(), customer);
        assertThat(readToTheEnd(customer, after.cursor()).candidates()).as("caught up").isEmpty();
    }

    @Test
    @Order(3)
    void recordsCrossingAPageBoundaryAreReadInOrderAndTheCursorMovesToTheNextPage() {
        // Not the customer of the emit test above: this one still holds only the seed.
        UUID customer = MockSources.demoCustomers().get(1);
        Read before = readToTheEnd(customer, Optional.empty());
        assertThat(before.cursor()).contains("0:" + SEED_RECORDS);

        List<String> emitted = mock.emit("CARD", customer, CardTransactionSource.PAGE_SIZE);
        Read after = readToTheEnd(customer, before.cursor());

        assertThat(after.candidates()).extracting(CanonicalCandidate::sourceTxnId).containsExactlyElementsOf(emitted);
        accepted(after.candidates(), customer);
        assertThat(after.cursor()).contains("1:" + SEED_RECORDS);
    }
}
