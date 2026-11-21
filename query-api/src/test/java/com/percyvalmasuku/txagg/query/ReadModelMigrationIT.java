package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The read-model migrations of Stories 1.6 and 1.7, run by the service itself as the {@code query} role on the
 * compose image with the shared init script: {@code read_transaction} with the constraints of the
 * ingestion store mirrored, and the list index. Beside it only the taxonomy tables of Story 3.1,
 * whose content {@code TaxonomyMigrationIT} checks. Kafka is not used: its address only satisfies the
 * placeholder, nothing is declared and the listener does not start.
 */
class ReadModelMigrationIT {

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();

    private static ConfigurableApplicationContext context;

    @BeforeAll
    static void migrate() {
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.put("txagg.kafka.bootstrap-servers", "localhost:9");
        properties.put("txagg.registry.url", "http://localhost:9");
        properties.put("spring.kafka.admin.auto-create", false);
        properties.put("spring.kafka.listener.auto-startup", false);
        properties.put("logging.level.org.apache.kafka", "OFF");
        context = new SpringApplicationBuilder(QueryApiApplication.class)
                .web(WebApplicationType.NONE)
                .run(QueryDatabase.arguments(properties));
    }

    @AfterAll
    static void stop() {
        if (context != null) {
            context.close();
        }
    }

    @BeforeEach
    void empty() throws Exception {
        DATABASE.asAdmin("truncate query.read_transaction");
    }

    @Test
    void createsOnlyTheReadModelTheTaxonomyAndTheDailyRollupsBesideTheFlywayHistory() throws Exception {
        List<String> tables = DATABASE.asAdmin(
                "select table_name from information_schema.tables where table_schema = 'query' order by 1");

        assertThat(tables).containsExactly(
                "category", "category_group", "daily_rollup", "flyway_schema_history", "read_transaction");
        assertThat(DATABASE.asAdmin("select distinct tableowner from pg_tables where schemaname = 'query'"))
                .containsExactly("query");
    }

    @Test
    void holdsTheCanonicalFieldsBusinessDateCategoryStatusRulesetAndOverrideTime() throws Exception {
        List<String> columns = DATABASE.asAdmin("""
                select column_name || ' ' || data_type
                       || coalesce('(' || numeric_precision || ',' || numeric_scale || ')', '')
                       || coalesce('(' || character_maximum_length || ')', '')
                       || case is_nullable when 'YES' then ' null' else ' not null' end
                  from information_schema.columns
                 where table_schema = 'query' and table_name = 'read_transaction'
                 order by ordinal_position""");

        assertThat(columns).containsExactly(
                "transaction_id uuid not null",
                "customer_id uuid not null",
                "source text not null",
                "source_txn_id text not null",
                "amount numeric(19,4) not null",
                "currency character(3) not null",
                "direction text not null",
                "transacted_at timestamp with time zone not null",
                "business_date date not null",
                "description text not null",
                "mcc character(4) null",
                "masked_card_ref text null",
                "category_code text null",
                "categorisation_status text not null",
                "ruleset_version integer(32,0) null",
                "overridden_at timestamp with time zone null");
        assertThat(DATABASE.asAdmin("""
                        select a.attname from pg_index i
                          join pg_attribute a on a.attrelid = i.indrelid and a.attnum = any(i.indkey)
                         where i.indrelid = 'query.read_transaction'::regclass and i.indisprimary"""))
                .containsExactly("transaction_id");
        assertThat(DATABASE.asAdmin("select indexname from pg_indexes where schemaname = 'query'"
                        + " and tablename = 'read_transaction' order by 1"))
                .as("the primary key, the list index of Story 1.7 and the filter indexes of Story 5.2, nothing else")
                .containsExactly("read_transaction_customer_business_date_idx", "read_transaction_customer_category_idx",
                        "read_transaction_customer_list_idx", "read_transaction_pkey");
    }

    @Test
    void listIndexServesTheKeysetOrderOfOneCustomer() throws Exception {
        assertThat(DATABASE.asAdmin("select indexdef from pg_indexes where schemaname = 'query'"
                        + " and indexname = 'read_transaction_customer_list_idx'"))
                .singleElement(InstanceOfAssertFactories.STRING)
                .endsWith("USING btree (customer_id, transacted_at DESC, transaction_id DESC)");
    }

    @Test
    void filterIndexesAreLedByTheCustomerAndTheCategoryOneIsInKeysetOrder() throws Exception {
        assertThat(DATABASE.asAdmin("select indexdef from pg_indexes where schemaname = 'query'"
                        + " and indexname = 'read_transaction_customer_business_date_idx'"))
                .singleElement(InstanceOfAssertFactories.STRING)
                .endsWith("USING btree (customer_id, business_date)");
        assertThat(DATABASE.asAdmin("select indexdef from pg_indexes where schemaname = 'query'"
                        + " and indexname = 'read_transaction_customer_category_idx'"))
                .singleElement(InstanceOfAssertFactories.STRING)
                .endsWith("USING btree (customer_id, category_code, transacted_at DESC, transaction_id DESC)");
    }

    @Test
    void migrationsAreTheReadModelTheListIndexTheTaxonomyTheRollupsTheFilterIndexesTheOverrideTimeAndItsReference() throws Exception {
        assertThat(DATABASE.asAdmin("select coalesce(version, 'R') || ' ' || description"
                        + " from query.flyway_schema_history where success order by installed_rank"))
                .containsExactly("1 read model", "2 transaction list index", "3 taxonomy", "4 categorised read model",
                        "5 daily rollup", "7 transaction filter indexes", "8 transaction overridden at", "R taxonomy");
    }

    @Test
    void acceptsAValidPendingAndAValidCategorisedRow() throws Exception {
        insert(Map.of());
        insert(Map.of("category_code", "'STOCK_AND_SUPPLIES'", "categorisation_status", "'CATEGORISED'",
                "ruleset_version", "3", "mcc", "null", "masked_card_ref", "null", "source", "'EFT'"));

        assertThat(DATABASE.asAdmin("select count(*) from query.read_transaction")).containsExactly("2");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
        "amount                | 0                   | read_transaction_amount_ck",
        "amount                | -1                  | read_transaction_amount_ck",
        "source                | 'FAX'               | read_transaction_source_ck",
        "direction             | 'SIDEWAYS'          | read_transaction_direction_ck",
        "currency              | 'zar'               | read_transaction_currency_ck",
        "mcc                   | '54a1'              | read_transaction_mcc_ck",
        "masked_card_ref       | '4111111111111111'  | read_transaction_masked_card_ref_ck",
        "category_code         | 'UTILITIES'         | read_transaction_pending_category_ck",
        "categorisation_status | 'OVERRIDDEN'        | read_transaction_pending_category_ck"
    })
    void refusesWhatTheIngestionStoreRefusesAndACategoryOnAPendingRow(
            String column, String value, String constraint) {
        assertThatThrownBy(() -> insert(Map.of(column, value))).hasMessageContaining(constraint);
    }

    @Test
    void refusesACategoryOutsideTheTaxonomyCopyAndACategorisedRowWithoutAPositiveRuleset() {
        Map<String, String> categorised = Map.of("category_code", "'UTILITIES'", "categorisation_status",
                "'CATEGORISED'", "ruleset_version", "1");
        Map<String, String> unknownCode = new HashMap<>(categorised);
        unknownCode.put("category_code", "'GROCERIES'");
        Map<String, String> noRuleset = new HashMap<>(categorised);
        noRuleset.put("ruleset_version", "null");
        Map<String, String> zeroRuleset = new HashMap<>(categorised);
        zeroRuleset.put("ruleset_version", "0");

        assertThatThrownBy(() -> insert(unknownCode)).hasMessageContaining("read_transaction_category_fk");
        assertThatThrownBy(() -> insert(noRuleset)).hasMessageContaining("read_transaction_categorised_ruleset_ck");
        assertThatThrownBy(() -> insert(zeroRuleset)).hasMessageContaining("read_transaction_ruleset_version_ck");
    }

    @Test
    void theOverrideTimeComesWithNoConstraintOfItsOwn() throws Exception {
        assertThat(DATABASE.asAdmin("select conname from pg_constraint where conrelid = 'query.read_transaction'::regclass"
                        + " and contype <> 'n' order by 1"))
                .as("V8 adds the overridden_at column only")
                .containsExactly("read_transaction_amount_ck", "read_transaction_categorised_ruleset_ck",
                        "read_transaction_category_fk", "read_transaction_currency_ck", "read_transaction_direction_ck",
                        "read_transaction_masked_card_ref_ck", "read_transaction_mcc_ck",
                        "read_transaction_pending_category_ck", "read_transaction_pkey",
                        "read_transaction_ruleset_version_ck", "read_transaction_source_ck",
                        "read_transaction_status_ck");
    }

    @Test
    void refusesAStatusOutsideTheThreeKnownOnes() {
        assertThatThrownBy(() -> insert(Map.of(
                        "categorisation_status", "'UNCATEGORISED'", "category_code", "'OTHER'")))
                .hasMessageContaining("read_transaction_status_ck");
    }

    /** Inserts a valid pending card row as the superuser, with {@code overrides} as SQL literals. */
    private static void insert(Map<String, String> overrides) throws Exception {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("transaction_id", "'" + UUID.randomUUID() + "'");
        values.put("customer_id", "'" + UUID.randomUUID() + "'");
        values.put("source", "'CARD'");
        values.put("source_txn_id", "'C-1'");
        values.put("amount", "12.3400");
        values.put("currency", "'ZAR'");
        values.put("direction", "'DEBIT'");
        values.put("transacted_at", "'2026-11-16T23:30:00Z'");
        values.put("business_date", "'2026-11-17'");
        values.put("description", "'Synthetic purchase'");
        values.put("mcc", "'5411'");
        values.put("masked_card_ref", "'****1234'");
        values.put("category_code", "null");
        values.put("categorisation_status", "'PENDING'");
        values.put("ruleset_version", "null");
        values.putAll(overrides);
        DATABASE.asAdmin("insert into query.read_transaction (" + String.join(", ", values.keySet())
                + ") values (" + String.join(", ", values.values()) + ")");
    }
}
