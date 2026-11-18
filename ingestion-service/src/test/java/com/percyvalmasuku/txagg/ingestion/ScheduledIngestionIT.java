package com.percyvalmasuku.txagg.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Card, EFT, cash-voucher and POS transactions arrive on their own: the service runs with the demo profile, its
 * scheduler on and no web server, so nothing but the scheduler can start ingestion. Every source
 * is the packaged {@code mock-sources} image.
 */
class ScheduledIngestionIT {

    private static final int SEED_RECORDS = 25;
    private static final Duration PATIENCE = Duration.ofSeconds(60);
    private static final Duration POLL_INTERVAL = Duration.ofSeconds(1);

    @Test
    void theSchedulerStoresEveryDemoCustomersTransactionsOfAllFourSourcesAndThenOnlyNewOnes() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        List<UUID> customers = MockSources.demoCustomers();
        long seeded = (long) SEED_RECORDS * customers.size();
        try (MockSources mock = MockSources.start()) {
            Map<String, Object> properties = new HashMap<>(database.properties());
            properties.put("txagg.ingestion.scheduler.enabled", true);
            properties.put("txagg.ingestion.poll-interval", POLL_INTERVAL.toSeconds() + "s");
            properties.put("txagg.ingestion.card.base-url", mock.baseUrl());
            properties.put("txagg.ingestion.eft.base-url", mock.baseUrl());
            properties.put("txagg.ingestion.cash-voucher.base-url", mock.baseUrl());
            properties.put("txagg.ingestion.pos.base-url", mock.baseUrl());

            try (ConfigurableApplicationContext context = new SpringApplicationBuilder(IngestionServiceApplication.class)
                    .web(WebApplicationType.NONE)
                    .profiles("demo")
                    .run(IngestionDatabase.arguments(properties))) {
                assertThat(context).as("no server: no request can be made").isNotInstanceOf(WebServerApplicationContext.class);

                await().atMost(PATIENCE).untilAsserted(() -> assertThat(rowsPerSource(database))
                        .containsExactly(seeded, seeded, seeded, seeded));
                for (String source : List.of("CARD", "EFT", "CASH_VOUCHER", "POS")) {
                    assertThat(perCustomer(database, source)).as(source)
                            .containsOnlyKeys(customers.stream().map(UUID::toString).toList())
                            .allSatisfy((customer, count) -> assertThat(count).isEqualTo(SEED_RECORDS));
                }
                await().atMost(PATIENCE).untilAsserted(() -> assertThat(database.asAdmin(
                                "select distinct cursor from ingestion.source_cursor where source = 'CARD'"))
                        .containsExactly("0:" + SEED_RECORDS));
                // One EFT cursor row per customer, inserted on first use, holding the token the mock
                // returns at that customer's end.
                List<String> expectedEftCursors = customers.stream()
                        .sorted()
                        .map(id -> id + "=" + mock.eftEnd(id))
                        .toList();
                await().atMost(PATIENCE).untilAsserted(() -> assertThat(cursors(database, "EFT"))
                        .containsExactlyInAnyOrderElementsOf(expectedEftCursors));
                assertVoucherCursorsAtTheEnd(database, mock, customers);
                assertPosCursorsAtTheEnd(database, mock, customers);
                Map<String, String> firstIds = ids(database);
                List<String> eftCursors = cursors(database, "EFT");
                List<String> voucherCursors = cursors(database, "CASH_VOUCHER");
                List<String> posCursors = cursors(database, "POS");
                assertCardFieldsOnlyOnCardRows(database);
                assertBothVoucherDirectionsAreStored(database);
                assertPosDirectionsFollowTheSign(database);
                // The scheduled poll is the ingest span: every outbox row holds its traceparent.
                assertThat(database.asAdmin("select count(*) from ingestion.outbox"))
                        .containsExactly(Long.toString(4 * seeded));
                assertThat(database.asAdmin("select count(*) from ingestion.outbox where traceparent is null"))
                        .containsExactly("0");

                // Further rounds store nothing again and leave the EFT, voucher and POS cursors where they are.
                LockSupport.parkNanos(POLL_INTERVAL.multipliedBy(4).toNanos());
                assertThat(rowsPerSource(database)).containsExactly(seeded, seeded, seeded, seeded);
                assertThat(List.of(cursors(database, "EFT"), cursors(database, "CASH_VOUCHER"), cursors(database, "POS")))
                        .containsExactly(eftCursors, voucherCursors, posCursors);
                assertThat(database.asAdmin("select count(*) from ("
                                + "select source, source_txn_id from ingestion.canonical_transaction"
                                + " group by source, source_txn_id having count(*) > 1) duplicates"))
                        .containsExactly("0");

                List<String> emittedCard = mock.emit("CARD", customers.getFirst(), 2);
                List<String> emittedEft = mock.emit("EFT", customers.getLast(), 3);
                List<String> emittedVoucher = mock.emit("CASH_VOUCHER", customers.get(1), 4);
                List<String> emittedPos = mock.emit("POS", customers.get(2), 5);

                await().atMost(PATIENCE).untilAsserted(() -> assertThat(rowsPerSource(database))
                        .containsExactly(seeded + 2, seeded + 3, seeded + 4, seeded + 5));
                Map<String, String> after = ids(database);
                assertThat(after).containsAllEntriesOf(firstIds);
                assertThat(after.keySet())
                        .containsAll(emittedCard.stream().map(id -> "CARD:" + id).toList())
                        .containsAll(emittedEft.stream().map(id -> "EFT:" + id).toList())
                        .containsAll(emittedVoucher.stream().map(id -> "CASH_VOUCHER:" + id).toList())
                        .containsAll(emittedPos.stream().map(id -> "POS:" + id).toList());
                assertVoucherCursorsAtTheEnd(database, mock, customers);
                assertPosCursorsAtTheEnd(database, mock, customers);
            }
        }
    }

    /**
     * One cash-voucher cursor row per customer, inserted on first use, holding the {@code lastSeq}
     * the mock returns at that customer's end: source-wide, so each customer's differs.
     */
    private static void assertVoucherCursorsAtTheEnd(IngestionDatabase database, MockSources mock, List<UUID> customers) {
        List<String> expected = customers.stream()
                .sorted()
                .map(id -> id + "=" + mock.cashVoucherEnd(id))
                .toList();
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(cursors(database, "CASH_VOUCHER"))
                .containsExactlyInAnyOrderElementsOf(expected));
    }

    /**
     * One POS cursor row per customer, inserted on first use, holding the {@code saleId} of the last
     * sale the mock holds for that customer.
     */
    private static void assertPosCursorsAtTheEnd(IngestionDatabase database, MockSources mock, List<UUID> customers) {
        List<String> expected = customers.stream()
                .sorted()
                .map(id -> id + "=" + mock.posEnd(id))
                .toList();
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(cursors(database, "POS"))
                .containsExactlyInAnyOrderElementsOf(expected));
    }

    /** Settlements are credits; refunds and fees are debits; both directions are stored. */
    private static void assertPosDirectionsFollowTheSign(IngestionDatabase database) throws Exception {
        assertThat(database.asAdmin("select distinct direction from ingestion.canonical_transaction"
                        + " where source = 'POS'"))
                .containsExactlyInAnyOrder("CREDIT", "DEBIT");
        assertThat(database.asAdmin("select count(*) from ingestion.canonical_transaction where source = 'POS'"
                        + " and ((description ilike '%settlement%' and direction <> 'CREDIT')"
                        + " or ((description ilike '%refund%' or description ilike '%fee%') and direction <> 'DEBIT'))"))
                .containsExactly("0");
        assertThat(database.asAdmin("select count(*) from ingestion.canonical_transaction where source = 'POS'"
                        + " and description ilike '%settlement%'"))
                .doesNotContain("0");
    }

    /** Card references are masked; no other source has an MCC or a card reference. */
    private static void assertCardFieldsOnlyOnCardRows(IngestionDatabase database) throws Exception {
        assertThat(database.asAdmin("select count(*) from ingestion.canonical_transaction"
                        + " where source = 'CARD' and masked_card_ref !~ '^\\*{4}[0-9]{4}$'"))
                .containsExactly("0");
        assertThat(database.asAdmin("select count(*) from ingestion.canonical_transaction"
                        + " where source in ('EFT', 'CASH_VOUCHER', 'POS')"
                        + " and (mcc is not null or masked_card_ref is not null)"))
                .containsExactly("0");
    }

    /** Purchases are debits and redemptions credits, each with its own label. */
    private static void assertBothVoucherDirectionsAreStored(IngestionDatabase database) throws Exception {
        assertThat(database.asAdmin("select distinct direction || '=' || split_part(description, ' | ', 1)"
                        + " from ingestion.canonical_transaction where source = 'CASH_VOUCHER'"))
                .containsExactlyInAnyOrder("DEBIT=Cash voucher purchase", "CREDIT=Cash voucher redemption");
    }

    /** Stored rows of {@code CARD}, {@code EFT}, {@code CASH_VOUCHER} and {@code POS}, in that order. */
    private static List<Long> rowsPerSource(IngestionDatabase database) throws Exception {
        return List.of(rows(database, "CARD"), rows(database, "EFT"), rows(database, "CASH_VOUCHER"),
                rows(database, "POS"));
    }

    private static long rows(IngestionDatabase database, String source) throws Exception {
        return Long.parseLong(database.asAdmin(
                        "select count(*) from ingestion.canonical_transaction where source = '" + source + "'")
                .getFirst());
    }

    private static Map<String, Long> perCustomer(IngestionDatabase database, String source) throws Exception {
        return database.asAdmin("select customer_id || '=' || count(*) from ingestion.canonical_transaction"
                        + " where source = '" + source + "' group by customer_id")
                .stream()
                .map(row -> row.split("="))
                .collect(Collectors.toMap(parts -> parts[0], parts -> Long.parseLong(parts[1])));
    }

    private static List<String> cursors(IngestionDatabase database, String source) throws Exception {
        return database.asAdmin("select customer_id || '=' || cursor from ingestion.source_cursor"
                + " where source = '" + source + "' order by customer_id");
    }

    /** {@code <source>:<source_txn_id>} to {@code id} of every row. */
    private static Map<String, String> ids(IngestionDatabase database) throws Exception {
        return database.asAdmin("select source || ':' || source_txn_id || '=' || id"
                        + " from ingestion.canonical_transaction")
                .stream()
                .map(row -> row.split("=", 2))
                .collect(Collectors.toMap(parts -> parts[0], parts -> parts[1]));
    }
}
