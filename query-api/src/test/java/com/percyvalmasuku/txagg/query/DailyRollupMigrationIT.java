package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.query.adapter.out.persistence.TaxonomySeed;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * {@code V5__daily_rollup.sql} on a read model that already holds transactions: it fills the
 * rollups from them, grouped by their stored business date, pending ones under the pending marker,
 * and the table refuses a negative amount. Flyway runs as the {@code query} role, first up to V4,
 * then to the end, as an upgrade of a running system would.
 */
class DailyRollupMigrationIT {

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();
    private static final String CUSTOMER = "'5b1e1f3a-0000-4000-8000-000000000001'";

    @BeforeAll
    static void migrateWithTransactionsInTheReadModel() throws Exception {
        flyway().target("4").load().migrate();
        // Two categorised debits on one key (one at 23:30 UTC, stored as the next business date), a
        // pending debit on the same day, and a credit on another.
        insert("2026-11-16T23:30:00Z", "2026-11-17", "'DEBIT'", "10.0000", "'UTILITIES'", "'CATEGORISED'");
        insert("2026-11-17T08:00:00Z", "2026-11-17", "'DEBIT'", "2.5000", "'UTILITIES'", "'CATEGORISED'");
        insert("2026-11-17T08:00:00Z", "2026-11-17", "'DEBIT'", "7.0000", "null", "'PENDING'");
        insert("2026-11-18T08:00:00Z", "2026-11-18", "'CREDIT'", "100.0000", "'SALES_REVENUE'", "'CATEGORISED'");

        assertThat(flyway().target("5").load().migrate().migrationsExecuted).isEqualTo(1);
    }

    private static FluentConfiguration flyway() {
        Map<String, Object> properties = DATABASE.properties();
        String url = "jdbc:postgresql://" + properties.get("txagg.db.host") + ":" + properties.get("txagg.db.port")
                + "/" + properties.get("txagg.db.name") + "?currentSchema=query";
        return Flyway.configure()
                .dataSource(url, "query", (String) properties.get("txagg.db.password"))
                .schemas("query")
                .defaultSchema("query")
                .createSchemas(false)
                .javaMigrations(new TaxonomySeed());
    }

    @Test
    void fillsTheRollupsFromTheTransactionsAlreadyInTheReadModel() throws Exception {
        assertThat(DATABASE.asAdmin("""
                        select business_date || ' ' || currency || ' ' || source || ' ' || direction || ' '
                               || category_code || ' ' || amount
                          from query.daily_rollup where customer_id = %s order by 1""".formatted(CUSTOMER)))
                .containsExactly(
                        "2026-11-17 ZAR EFT DEBIT (pending) 7.0000",
                        "2026-11-17 ZAR EFT DEBIT UTILITIES 12.5000",
                        "2026-11-18 ZAR EFT CREDIT SALES_REVENUE 100.0000");
    }

    @Test
    void refusesANegativeRollup() {
        assertThatThrownBy(() -> DATABASE.asAdmin("""
                        insert into query.daily_rollup
                        values (%s, '2026-11-19', 'ZAR', 'EFT', 'DEBIT', 'UTILITIES', -0.0001)""".formatted(CUSTOMER)))
                .hasMessageContaining("daily_rollup_amount_ck");
    }

    private static void insert(
            String transactedAt, String businessDate, String direction, String amount, String category, String status)
            throws Exception {
        String ruleset = category.equals("null") ? "null" : "1";
        DATABASE.asAdmin("""
                insert into query.read_transaction (transaction_id, customer_id, source, source_txn_id, amount,
                    currency, direction, transacted_at, business_date, description, category_code,
                    categorisation_status, ruleset_version)
                values (gen_random_uuid(), %s, 'EFT', gen_random_uuid()::text, %s, 'ZAR', %s,
                    '%s', '%s', 'Synthetic payment', %s, %s, %s)""".formatted(
                CUSTOMER, amount, direction, transactedAt, businessDate, category, status, ruleset));
    }
}
