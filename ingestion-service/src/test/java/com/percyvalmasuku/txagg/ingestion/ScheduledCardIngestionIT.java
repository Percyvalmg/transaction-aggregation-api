package com.percyvalmasuku.txagg.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Card transactions arrive on their own: the service runs with the demo profile, its scheduler on
 * and no web server, so nothing but the scheduler can start ingestion. The card source is the
 * packaged {@code mock-sources} image.
 */
class ScheduledCardIngestionIT {

    private static final int SEED_RECORDS = 25;
    private static final Duration PATIENCE = Duration.ofSeconds(60);

    @Test
    void theSchedulerStoresEveryDemoCustomersCardTransactionsAndThenOnlyNewOnes() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        List<UUID> customers = MockSources.demoCustomers();
        try (MockSources mock = MockSources.start()) {
            Map<String, Object> properties = new HashMap<>(database.properties());
            properties.put("txagg.ingestion.scheduler.enabled", true);
            properties.put("txagg.ingestion.poll-interval", "1s");
            properties.put("txagg.ingestion.card.base-url", mock.baseUrl());

            try (ConfigurableApplicationContext context = new SpringApplicationBuilder(IngestionServiceApplication.class)
                    .web(WebApplicationType.NONE)
                    .profiles("demo")
                    .run(IngestionDatabase.arguments(properties))) {
                assertThat(context).as("no server: no request can be made").isNotInstanceOf(WebServerApplicationContext.class);

                await().atMost(PATIENCE).untilAsserted(() -> assertThat(cardRows(database))
                        .isEqualTo(SEED_RECORDS * customers.size()));
                assertThat(perCustomer(database)).containsOnlyKeys(customers.stream().map(UUID::toString).toList())
                        .allSatisfy((customer, count) -> assertThat(count).isEqualTo(SEED_RECORDS));
                await().atMost(PATIENCE).untilAsserted(() -> assertThat(database.asAdmin(
                                "select distinct cursor from ingestion.source_cursor where source = 'CARD'"))
                        .containsExactly("0:" + SEED_RECORDS));
                Map<String, String> firstIds = ids(database);
                assertThat(database.asAdmin("select count(*) from ingestion.canonical_transaction"
                                + " where masked_card_ref !~ '^\\*{4}[0-9]{4}$'"))
                        .containsExactly("0");
                // The scheduled poll is the ingest span: every outbox row holds its traceparent.
                assertThat(database.asAdmin("select count(*) from ingestion.outbox"))
                        .containsExactly(Long.toString(SEED_RECORDS * customers.size()));
                assertThat(database.asAdmin("select count(*) from ingestion.outbox where traceparent is null"))
                        .containsExactly("0");

                List<String> emitted = mock.emitCard(customers.getFirst(), 2);

                await().atMost(PATIENCE).untilAsserted(() -> assertThat(cardRows(database))
                        .isEqualTo(SEED_RECORDS * customers.size() + 2));
                Map<String, String> after = ids(database);
                assertThat(after).containsAllEntriesOf(firstIds);
                assertThat(after.keySet()).containsAll(emitted);
            }
        }
    }

    private static long cardRows(IngestionDatabase database) throws Exception {
        return Long.parseLong(database.asAdmin(
                        "select count(*) from ingestion.canonical_transaction where source = 'CARD'")
                .getFirst());
    }

    private static Map<String, Long> perCustomer(IngestionDatabase database) throws Exception {
        return database.asAdmin("select customer_id || '=' || count(*) from ingestion.canonical_transaction"
                        + " where source = 'CARD' group by customer_id")
                .stream()
                .map(row -> row.split("="))
                .collect(Collectors.toMap(parts -> parts[0], parts -> Long.parseLong(parts[1])));
    }

    /** {@code source_txn_id} to {@code id} of every card row. */
    private static Map<String, String> ids(IngestionDatabase database) throws Exception {
        return database.asAdmin("select source_txn_id || '=' || id from ingestion.canonical_transaction"
                        + " where source = 'CARD'")
                .stream()
                .map(row -> row.split("=", 2))
                .collect(Collectors.toMap(parts -> parts[0], parts -> parts[1]));
    }
}
