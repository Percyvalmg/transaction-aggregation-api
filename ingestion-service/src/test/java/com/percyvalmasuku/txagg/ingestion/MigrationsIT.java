package com.percyvalmasuku.txagg.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.ingestion.application.IngestionStore;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The service's migrations on an empty database, with and without the {@code demo} profile. Each
 * test starts the service on a database of its own.
 */
class MigrationsIT {

    private static final List<String> TABLES =
            List.of("canonical_transaction", "customer_registry", "flyway_schema_history", "source_cursor");

    private static ConfigurableApplicationContext start(IngestionDatabase database, String... profiles) {
        return new SpringApplicationBuilder(IngestionServiceApplication.class)
                .web(WebApplicationType.NONE)
                .profiles(profiles)
                .properties(database.properties())
                .run();
    }

    @Test
    void withoutTheDemoProfileTheThreeTablesExistAndTheRegistryIsEmpty() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        try (ConfigurableApplicationContext context = start(database)) {
            assertThat(database.asAdmin(
                            "select tablename from pg_tables where schemaname = 'ingestion' order by 1"))
                    .containsExactlyElementsOf(TABLES);
            assertThat(database.asAdmin("select count(*) from pg_tables where tablename in "
                            + "('canonical_transaction', 'customer_registry', 'source_cursor')"
                            + " and schemaname <> 'ingestion'"))
                    .containsExactly("0");
            assertThat(context.getBean(IngestionStore.class).registeredCustomers()).isEmpty();
        }
    }

    @Test
    void keysAndNullabilityAreThoseOfTheStore() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        try (ConfigurableApplicationContext ignored = start(database)) {
            assertThat(database.asAdmin("""
                            select pg_get_constraintdef(c.oid) from pg_constraint c
                              join pg_class t on t.oid = c.conrelid
                              join pg_namespace n on n.oid = t.relnamespace
                             where n.nspname = 'ingestion' and c.contype in ('p', 'u', 'c')
                               and t.relname in ('source_cursor', 'canonical_transaction')
                             order by t.relname, c.contype, c.conname"""))
                    .containsExactly(
                            "CHECK ((amount > (0)::numeric))",
                            "CHECK ((currency ~ '^[A-Z]{3}$'::text))",
                            "CHECK ((direction = ANY (ARRAY['CREDIT'::text, 'DEBIT'::text])))",
                            "CHECK ((masked_card_ref ~ '^\\*{4}[0-9]{4}$'::text))",
                            "CHECK ((mcc ~ '^[0-9]{4}$'::text))",
                            "CHECK ((source = ANY (ARRAY['CARD'::text, 'EFT'::text, 'CASH_VOUCHER'::text, 'POS'::text])))",
                            "PRIMARY KEY (id)",
                            "UNIQUE (source, source_txn_id)",
                            "CHECK (((locked_until IS NULL) = (lease_holder IS NULL)))",
                            "CHECK ((source = ANY (ARRAY['CARD'::text, 'EFT'::text, 'CASH_VOUCHER'::text, 'POS'::text])))",
                            "PRIMARY KEY (source, customer_id)");
            assertThat(database.asAdmin("""
                            select column_name || ':' || is_nullable || ':' || data_type
                              from information_schema.columns
                             where table_schema = 'ingestion' and table_name = 'source_cursor'
                             order by ordinal_position"""))
                    .containsExactly(
                            "source:NO:text",
                            "customer_id:NO:uuid",
                            "cursor:YES:text",
                            "locked_until:YES:timestamp with time zone",
                            "lease_holder:YES:uuid");
            assertThat(database.asAdmin("""
                            select column_name || ':' || is_nullable || ':' || data_type
                                   || coalesce(':' || numeric_precision || ',' || numeric_scale, '')
                              from information_schema.columns
                             where table_schema = 'ingestion' and table_name = 'canonical_transaction'
                               and column_name in ('amount', 'mcc', 'masked_card_ref', 'transacted_at')
                             order by ordinal_position"""))
                    .containsExactly(
                            "amount:NO:numeric:19,4",
                            "transacted_at:NO:timestamp with time zone",
                            "mcc:YES:character",
                            "masked_card_ref:YES:text");
        }
    }

    @Test
    void theDemoProfileRegistersExactlyTheFixtureCustomers() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        List<UUID> fixture = fixtureIds();
        assertThat(fixture).hasSize(3);

        try (ConfigurableApplicationContext context = start(database, "demo")) {
            assertThat(context.getBean(IngestionStore.class).registeredCustomers())
                    .containsExactlyInAnyOrderElementsOf(fixture);
        }
        // Started again on the same database, the seed changes nothing.
        try (ConfigurableApplicationContext context = start(database, "demo")) {
            assertThat(context.getBean(IngestionStore.class).registeredCustomers())
                    .containsExactlyInAnyOrderElementsOf(fixture);
        }
        assertThat(database.asAdmin(
                        "select tablename from pg_tables where schemaname = 'ingestion' order by 1"))
                .containsExactlyElementsOf(TABLES);
    }

    @Test
    void aDatabaseSeededUnderDemoStillStartsWithoutTheProfile() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        try (ConfigurableApplicationContext ignored = start(database, "demo")) {
            // Seeds the registry and records the repeatable migration as applied.
        }

        try (ConfigurableApplicationContext context = start(database)) {
            assertThat(context.getBean(IngestionStore.class).registeredCustomers())
                    .containsExactlyInAnyOrderElementsOf(fixtureIds());
        }
    }

    private static List<UUID> fixtureIds() throws IOException {
        try (InputStream in = MigrationsIT.class.getClassLoader().getResourceAsStream("fixtures/demo-customers.json")) {
            List<UUID> ids = new ArrayList<>();
            for (JsonNode customer : JsonMapper.shared().readTree(in).path("customers")) {
                ids.add(UUID.fromString(customer.path("customerId").asString()));
            }
            return ids;
        }
    }
}
