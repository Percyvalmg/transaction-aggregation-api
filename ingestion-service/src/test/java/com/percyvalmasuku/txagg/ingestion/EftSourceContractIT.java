package com.percyvalmasuku.txagg.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.ingestion.adapter.out.source.eft.EftSourceSettings;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.eft.EftTransactionSource;
import com.percyvalmasuku.txagg.ingestion.application.SourcePage;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalCandidate;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalTransaction;
import com.percyvalmasuku.txagg.ingestion.domain.Direction;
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
 * The EFT adapter's contract test: the adapter against the packaged {@code mock-sources} image,
 * with no stub in between. Every record the mock serves must normalise.
 */
// The seed is read before anything is emitted.
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class EftSourceContractIT {

    /** {@code EftMock.SEED_RECORDS_PER_CUSTOMER}. */
    private static final int SEED_RECORDS = 25;

    private static MockSources mock;
    private static EftTransactionSource adapter;

    @BeforeAll
    static void start() {
        mock = MockSources.start();
        adapter = new EftTransactionSource(
                new EftSourceSettings(mock.baseUrl(), Duration.ofSeconds(2), Duration.ofSeconds(5)));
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
            Normalisation result = candidate.normalise(Source.EFT, customer);
            assertThat(result).as("record %s", candidate.sourceTxnId()).isInstanceOf(Normalisation.Accepted.class);
            accepted.add(((Normalisation.Accepted) result).transaction());
        }
        return accepted;
    }

    private static List<String> ids(List<CanonicalCandidate> candidates) {
        return candidates.stream().map(CanonicalCandidate::sourceTxnId).toList();
    }

    @Test
    @Order(1)
    void everyDemoCustomersRecordsAreReadToTheEndAndAllNormalise() {
        List<UUID> customers = MockSources.demoCustomers();
        assertThat(customers).hasSize(3);
        Set<String> seen = new HashSet<>();
        Set<Direction> directions = new HashSet<>();

        for (UUID customer : customers) {
            Read read = readToTheEnd(customer, Optional.empty());

            assertThat(read.candidates()).hasSize(SEED_RECORDS);
            assertThat(read.cursor()).contains(mock.eftEnd(customer));
            List<CanonicalTransaction> transactions = accepted(read.candidates(), customer);
            assertThat(transactions).allSatisfy(transaction -> {
                assertThat(transaction.source()).isEqualTo(Source.EFT);
                assertThat(transaction.direction()).isNotNull();
                assertThat(transaction.mcc()).isNull();
                assertThat(transaction.maskedCardRef()).isNull();
                assertThat(transaction.amount().signum()).isPositive();
                assertThat(transaction.currency()).isEqualTo("ZAR");
                assertThat(transaction.description()).contains(" | ");
            });
            transactions.forEach(transaction -> directions.add(transaction.direction()));
            transactions.forEach(transaction -> assertThat(seen.add(transaction.sourceTxnId()))
                    .as("payment id %s appears once across customers", transaction.sourceTxnId())
                    .isTrue());
        }
        assertThat(directions).as("DR and CR both occur in the seed")
                .containsExactlyInAnyOrder(Direction.DEBIT, Direction.CREDIT);
    }

    @Test
    @Order(2)
    void recordsEmittedAfterAReadAreExactlyWhatTheStoredCursorReturns() {
        UUID customer = MockSources.demoCustomers().getLast();
        Read before = readToTheEnd(customer, Optional.empty());

        List<String> emitted = mock.emit("EFT", customer, 3);
        Read after = readToTheEnd(customer, before.cursor());

        assertThat(ids(after.candidates())).containsExactlyElementsOf(emitted);
        accepted(after.candidates(), customer);
        assertThat(readToTheEnd(customer, after.cursor()).candidates()).as("caught up").isEmpty();
    }

    @Test
    @Order(3)
    void readingAgainFromTheStartReturnsTheSameIdsInTheSameOrder() {
        UUID customer = MockSources.demoCustomers().getFirst();

        List<String> first = ids(readToTheEnd(customer, Optional.empty()).candidates());
        List<String> second = ids(readToTheEnd(customer, Optional.empty()).candidates());

        assertThat(second).isEqualTo(first).hasSize(SEED_RECORDS).doesNotHaveDuplicates();
    }

    @Test
    @Order(4)
    void moreThanOneBatchIsReadInOrder() {
        UUID customer = MockSources.demoCustomers().get(1);
        Read before = readToTheEnd(customer, Optional.empty());

        List<String> emitted = mock.emit("EFT", customer, EftTransactionSource.LIMIT + 5);
        SourcePage firstBatch = adapter.fetchPage(customer, before.cursor());
        Read after = readToTheEnd(customer, before.cursor());

        assertThat(firstBatch.candidates()).hasSize(EftTransactionSource.LIMIT);
        assertThat(ids(after.candidates())).containsExactlyElementsOf(emitted);
        accepted(after.candidates(), customer);
    }
}
