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
 * Card and EFT transactions arrive on their own: the service runs with the demo profile, its
 * scheduler on and no web server, so nothing but the scheduler can start ingestion. Both sources
 * are the packaged {@code mock-sources} image.
 */
class ScheduledIngestionIT {

    private static final int SEED_RECORDS = 25;
    private static final Duration PATIENCE = Duration.ofSeconds(60);
    private static final Duration POLL_INTERVAL = Duration.ofSeconds(1);

    @Test
    void theSchedulerStoresEveryDemoCustomersCardAndEftTransactionsAndThenOnlyNewOnes() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        List<UUID> customers = MockSources.demoCustomers();
        long seeded = (long) SEED_RECORDS * customers.size();
        try (MockSources mock = MockSources.start()) {
            Map<String, Object> properties = new HashMap<>(database.properties());
            properties.put("txagg.ingestion.scheduler.enabled", true);
            properties.put("txagg.ingestion.poll-interval", POLL_INTERVAL.toSeconds() + "s");
            properties.put("txagg.ingestion.card.base-url", mock.baseUrl());
            properties.put("txagg.ingestion.eft.base-url", mock.baseUrl());

            try (ConfigurableApplicationContext context = new SpringApplicationBuilder(IngestionServiceApplication.class)
                    .web(WebApplicationType.NONE)
                    .profiles("demo")
                    .run(IngestionDatabase.arguments(properties))) {
                assertThat(context).as("no server: no request can be made").isNotInstanceOf(WebServerApplicationContext.class);

                await().atMost(PATIENCE).untilAsserted(() -> {
                    assertThat(rows(database, "CARD")).isEqualTo(seeded);
                    assertThat(rows(database, "EFT")).isEqualTo(seeded);
                });
                for (String source : List.of("CARD", "EFT")) {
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
                await().atMost(PATIENCE).untilAsserted(() -> assertThat(eftCursors(database))
                        .containsExactlyInAnyOrderElementsOf(expectedEftCursors));
                Map<String, String> firstIds = ids(database);
                List<String> eftCursors = eftCursors(database);
                assertThat(database.asAdmin("select count(*) from ingestion.canonical_transaction"
                                + " where source = 'CARD' and masked_card_ref !~ '^\\*{4}[0-9]{4}$'"))
                        .containsExactly("0");
                assertThat(database.asAdmin("select count(*) from ingestion.canonical_transaction"
                                + " where source = 'EFT' and (mcc is not null or masked_card_ref is not null)"))
                        .containsExactly("0");
                // The scheduled poll is the ingest span: every outbox row holds its traceparent.
                assertThat(database.asAdmin("select count(*) from ingestion.outbox"))
                        .containsExactly(Long.toString(2 * seeded));
                assertThat(database.asAdmin("select count(*) from ingestion.outbox where traceparent is null"))
                        .containsExactly("0");

                // Further rounds store nothing again and leave the EFT cursors where they are.
                LockSupport.parkNanos(POLL_INTERVAL.multipliedBy(4).toNanos());
                assertThat(rows(database, "EFT")).isEqualTo(seeded);
                assertThat(eftCursors(database)).isEqualTo(eftCursors);
                assertThat(database.asAdmin("select count(*) from ("
                                + "select source, source_txn_id from ingestion.canonical_transaction"
                                + " group by source, source_txn_id having count(*) > 1) duplicates"))
                        .containsExactly("0");

                List<String> emittedCard = mock.emit("CARD", customers.getFirst(), 2);
                List<String> emittedEft = mock.emit("EFT", customers.getLast(), 3);

                await().atMost(PATIENCE).untilAsserted(() -> {
                    assertThat(rows(database, "CARD")).isEqualTo(seeded + 2);
                    assertThat(rows(database, "EFT")).isEqualTo(seeded + 3);
                });
                Map<String, String> after = ids(database);
                assertThat(after).containsAllEntriesOf(firstIds);
                assertThat(after.keySet()).containsAll(emittedCard.stream().map(id -> "CARD:" + id).toList());
                assertThat(after.keySet()).containsAll(emittedEft.stream().map(id -> "EFT:" + id).toList());
            }
        }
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

    private static List<String> eftCursors(IngestionDatabase database) throws Exception {
        return database.asAdmin("select customer_id || '=' || cursor from ingestion.source_cursor"
                + " where source = 'EFT' order by customer_id");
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
