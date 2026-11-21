package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.query.application.ReadModelStore;
import com.percyvalmasuku.txagg.query.domain.CategorisationStatus;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The JDBC read-model store against PostgreSQL on the compose image with the shared init script, as
 * the {@code query} role: every column survives insert, lock and update. Kafka is not used.
 */
class ReadModelStoreIT {

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();

    private static ConfigurableApplicationContext context;
    private static ReadModelStore store;
    private static TransactionTemplate transaction;

    @BeforeAll
    static void start() {
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.put("txagg.kafka.bootstrap-servers", "localhost:9");
        properties.put("txagg.registry.url", "http://localhost:9");
        properties.put("spring.kafka.admin.auto-create", false);
        properties.put("spring.kafka.listener.auto-startup", false);
        properties.put("logging.level.org.apache.kafka", "OFF");
        context = new SpringApplicationBuilder(QueryApiApplication.class)
                .web(WebApplicationType.NONE)
                .run(QueryDatabase.arguments(properties));
        store = context.getBean(ReadModelStore.class);
        transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    }

    @AfterAll
    static void stop() {
        if (context != null) {
            context.close();
        }
    }

    private static Optional<ReadTransaction> lock(UUID id) {
        return transaction.execute(status -> store.lock(id));
    }

    @Test
    void everyColumnRoundTripsThroughInsertLockAndUpdate() {
        UUID id = UUID.randomUUID();
        ReadTransaction pending = new ReadTransaction(
                id, UUID.randomUUID(), ReadTransaction.Source.CARD, "C-42", new BigDecimal("999999999999999.9999"),
                "ZAR", ReadTransaction.Direction.CREDIT, Instant.parse("2026-11-16T23:30:00.123Z"),
                LocalDate.parse("2026-11-17"), "Synthetic purchase", "0742", "****1234", null,
                CategorisationStatus.PENDING, null, null);

        Boolean inserted = transaction.execute(status -> store.insert(pending));
        Boolean insertedAgain = transaction.execute(status -> store.insert(pending));
        assertThat(inserted).isTrue();
        assertThat(insertedAgain).as("second insert of the id").isFalse();
        assertThat(lock(id)).contains(pending);

        ReadTransaction categorised = new ReadTransaction(
                id, pending.customerId(), ReadTransaction.Source.EFT, "E-7", new BigDecimal("0.0001"), "USD",
                ReadTransaction.Direction.DEBIT, Instant.parse("2026-11-15T08:00:00Z"), LocalDate.parse("2026-11-15"),
                "Another description", null, null, "STOCK_AND_SUPPLIES", CategorisationStatus.CATEGORISED, 7, null);
        transaction.executeWithoutResult(status -> {
            assertThat(store.lock(id)).contains(pending);
            store.update(categorised);
        });

        assertThat(lock(id)).contains(categorised);

        ReadTransaction overridden = categorised.overridden("TRANSFERS", Instant.parse("2026-11-21T08:00:00.123456Z"));
        transaction.executeWithoutResult(status -> store.update(overridden));

        assertThat(lock(id)).contains(overridden);
        assertThat(lock(UUID.randomUUID())).isEmpty();
    }

    @Test
    void updateOfAMissingRowFails() {
        ReadTransaction absent = new ReadTransaction(
                UUID.randomUUID(), UUID.randomUUID(), ReadTransaction.Source.POS, "P-1", BigDecimal.ONE, "ZAR",
                ReadTransaction.Direction.DEBIT, Instant.parse("2026-11-16T10:00:00Z"), LocalDate.parse("2026-11-16"),
                "d", null, null, null, CategorisationStatus.PENDING, null, null);

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> store.update(absent)))
                .isInstanceOf(IllegalStateException.class);
    }
}
