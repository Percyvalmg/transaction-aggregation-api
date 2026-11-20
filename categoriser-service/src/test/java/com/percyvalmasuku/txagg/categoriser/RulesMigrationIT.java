package com.percyvalmasuku.txagg.categoriser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.categoriser.adapter.out.persistence.TaxonomySeed;
import com.percyvalmasuku.txagg.categoriser.application.RulesetRepository;
import com.percyvalmasuku.txagg.categoriser.domain.CategorisationChain;
import com.percyvalmasuku.txagg.categoriser.domain.CategorisationStrategy;
import com.percyvalmasuku.txagg.categoriser.domain.Categorisation;
import com.percyvalmasuku.txagg.categoriser.domain.CategoryCode;
import com.percyvalmasuku.txagg.categoriser.domain.KeywordStrategy;
import com.percyvalmasuku.txagg.categoriser.domain.MccStrategy;
import com.percyvalmasuku.txagg.categoriser.domain.Ruleset;
import com.percyvalmasuku.txagg.categoriser.domain.TransactionToCategorise;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.Configuration;
import org.flywaydb.core.api.migration.Context;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The categoriser's migrations on a fresh schema, as the service runs them (Story 3.2): the taxonomy
 * copy equals the file of {@code contracts}, every rule names a category of it, the version starts
 * at 1 and rises with any change to the rules, and the seeded rules spread the mock sources' data
 * over several groups. The file is compared on its own, not through {@link TaxonomySeed}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RulesMigrationIT {

    private static final CategoriserDatabase DATABASE = CategoriserDatabase.start();
    private static final JdbcClient ADMIN = DATABASE.admin();
    private static final UUID CUSTOMER = UUID.fromString("7f3c1a52-0000-4000-8000-000000000001");

    /** The taxonomy tables rebuilt in the shape of the file's {@code groups}, in display order. */
    private static final String TABLES_AS_FILE = """
            select coalesce(jsonb_agg(jsonb_build_object('code', g.code, 'name', g.name, 'categories', (
                       select jsonb_agg(jsonb_build_object('code', c.code, 'name', c.name,
                                  'excludedFromSpend', c.excluded_from_spend) order by c.position)
                         from categoriser.category c where c.group_code = g.code))
                   order by g.position), '[]')::text
              from categoriser.category_group g""";

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private RulesetRepository rulesets;

    @Autowired
    private CategorisationChain chain;

    @Autowired
    private Flyway flyway;

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) {
        DATABASE.register(registry);
        // No broker or registry: this test needs neither, so no topic is declared and no listener runs.
        registry.add("txagg.kafka.bootstrap-servers", () -> "localhost:9");
        registry.add("txagg.registry.url", () -> "http://localhost:9/apis/registry/v3");
        registry.add("spring.kafka.admin.auto-create", () -> false);
        registry.add("spring.kafka.listener.auto-startup", () -> false);
        registry.add("logging.level.org.apache.kafka", () -> "OFF");
    }

    /** Tests before the last leave the version at 1, as the migrations set it. */
    @AfterEach
    void resetVersion() {
        ADMIN.sql("update categoriser.ruleset_version set version = 1, raised_in = null").update();
    }

    @Test
    @Order(1)
    void migrationsCreateTheTaxonomyCopyTheRulesAndTheVersion() {
        assertThat(ADMIN.sql("select tablename from pg_tables where schemaname = 'categoriser' order by 1")
                        .query(String.class)
                        .list())
                .containsExactly("category", "category_group", "flyway_schema_history", "keyword_rule",
                        "mcc_mapping", "ruleset_version");
        assertThat(jdbc.sql("select version from ruleset_version").query(Integer.class).list()).containsExactly(1);
        assertThat(jdbc.sql("select count(*) from mcc_mapping").query(Integer.class).single()).isPositive();
        assertThat(jdbc.sql("select count(*) from keyword_rule").query(Integer.class).single()).isPositive();
    }

    @Test
    @Order(1)
    void theTaxonomyTablesEqualTheFile() {
        JsonNode file = file();

        assertThat(file).isNotEmpty();
        assertThat(tables()).isEqualTo(file);
    }

    @Test
    @Order(1)
    void anUnchangedFileRunsNothingAndAChangedFileIsCopiedOnTheNextMigrate() {
        String changed = read().replace("\"Rent & premises\"", "\"Rent, lease & premises\"");
        assertThat(changed).isNotEqualTo(read());

        assertThat(migrateWith(new TaxonomySeed()).migrationsExecuted).isZero();
        try {
            assertThat(migrateWith(new TaxonomySeed(changed)).migrationsExecuted).isEqualTo(1);
            assertThat(tables()).isEqualTo(groups(changed));
        } finally {
            assertThat(migrateWith(new TaxonomySeed()).migrationsExecuted).as("back to the file").isEqualTo(1);
        }
        assertThat(tables()).isEqualTo(file());
    }

    @Test
    @Order(1)
    void theComparisonCatchesAnyDifferenceAndASeedRestoresTheFile() throws Exception {
        List<String> tampering = List.of(
                "update categoriser.category set name = 'Rent' where code = 'RENT_AND_PREMISES'",
                "update categoriser.category set group_code = 'FINANCIAL' where code = 'INSURANCE'",
                "update categoriser.category set excluded_from_spend = true where code = 'UTILITIES'",
                "update categoriser.category_group set name = 'Revenue' where code = 'INCOME'",
                "update categoriser.category set position = 99 where code = 'SALES_REVENUE'");

        for (String tamper : tampering) {
            ADMIN.sql(tamper).update();
            assertThat(tables()).as(tamper).isNotEqualTo(file());
            seed(new TaxonomySeed());
            assertThat(tables()).as("seeded again after " + tamper).isEqualTo(file());
        }
    }

    @ParameterizedTest
    @Order(1)
    @ValueSource(strings = {
        "insert into categoriser.category_group (code, name, position) values ('EXTRA', 'Extra', 8)",
        "insert into categoriser.category (code, group_code, name, excluded_from_spend, position)"
                + " values ('EXTRA', 'OPERATING', 'Extra', false, 21)"
    })
    void aCodeTheFileNoLongerHasStopsTheSeedAndChangesNothing(String extra) {
        ADMIN.sql(extra).update();
        try {
            assertThatThrownBy(() -> migrateWith(new TaxonomySeed(incomeRenamed())))
                    .hasStackTraceContaining("codes are never removed")
                    .hasStackTraceContaining("EXTRA");
        } finally {
            ADMIN.sql("delete from categoriser.category where code = 'EXTRA'").update();
            ADMIN.sql("delete from categoriser.category_group where code = 'EXTRA'").update();
        }
        assertThat(tables()).isEqualTo(file());
    }

    @Test
    @Order(1)
    void aRepeatedCodeStopsTheSeedAndRollsBackTheGroupsItHadWritten() {
        String repeated = incomeRenamed().replaceFirst("\"categories\": \\[",
                "\"categories\": [{\"code\": \"UTILITIES\", \"name\": \"Again\", \"excludedFromSpend\": false},");
        assertThat(repeated).as("the tampering applied").isNotEqualTo(incomeRenamed());

        assertThatThrownBy(() -> migrateWith(new TaxonomySeed(repeated)))
                .rootCause()
                .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState())
                        .as("cardinality violation").isEqualTo("21000"));
        assertThat(tables()).as("the renamed group is rolled back too").isEqualTo(file());
    }

    @Test
    @Order(1)
    void everyRuleNamesACategoryOfTheTaxonomy() {
        assertThat(jdbc.sql("""
                        select category_code from mcc_mapping
                        union select category_code from keyword_rule
                        except select code from category""")
                        .query(String.class)
                        .list())
                .isEmpty();
    }

    @ParameterizedTest
    @Order(1)
    @ValueSource(strings = {
        "insert into categoriser.mcc_mapping (mcc, category_code) values ('9998', 'NOT_A_CATEGORY')",
        "insert into categoriser.keyword_rule (keyword, category_code, priority) values ('nowhere', 'NOT_A_CATEGORY', 9998)",
        "delete from categoriser.category where code = 'UNCATEGORISED'"
    })
    void theRulesetIsNotReadWhileARuleOrTheFallbackNamesAnUnknownCategory(String change) throws Exception {
        ADMIN.sql(change).update();
        try {
            assertThatThrownBy(rulesets::current)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageMatching(".*(NOT_A_CATEGORY|UNCATEGORISED).*");
        } finally {
            ADMIN.sql("delete from categoriser.mcc_mapping where mcc = '9998'").update();
            ADMIN.sql("delete from categoriser.keyword_rule where keyword = 'nowhere'").update();
            seed(new TaxonomySeed());
        }
        assertThat(tables()).isEqualTo(file());
        assertThat(rulesets.current().version()).isEqualTo(version());
    }

    @Test
    @Order(1)
    void aTruncateRaisesTheVersionToo() {
        transactions.executeWithoutResult(status -> {
            jdbc.sql("truncate keyword_rule").update();
            assertThat(version()).isEqualTo(2);
            status.setRollbackOnly();
        });

        assertThat(version()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from keyword_rule").query(Integer.class).single()).isPositive();
    }

    @Test
    @Order(1)
    void aTransactionThatChangesTheRulesRaisesTheVersionOnce() {
        transactions.executeWithoutResult(status -> {
            jdbc.sql("insert into mcc_mapping (mcc, category_code) values ('9997', 'INSURANCE')").update();
            jdbc.sql("update keyword_rule set priority = priority + 5000 where keyword = 'rent'").update();
            jdbc.sql("delete from mcc_mapping where mcc = '9997'").update();
            jdbc.sql("update keyword_rule set priority = priority - 5000 where keyword = 'rent'").update();
        });
        assertThat(version()).isEqualTo(2);

        jdbc.sql("delete from keyword_rule where keyword = 'no such keyword'").update();
        assertThat(version()).as("a statement that changes no rule").isEqualTo(2);
    }

    @ParameterizedTest(name = "mcc {0}, \"{1}\" -> {2}")
    @Order(1)
    @CsvSource(nullValues = "null", delimiter = ';', value = {
        "4814; Lekker Telecoms;                                           TELECOMS_AND_INTERNET",
        "5541; Highveld Fuel Stop;                                        FUEL_AND_TRANSPORT",
        "5542; Karoo Garage;                                              FUEL_AND_TRANSPORT",
        "5300; Bulk Basics Wholesale;                                     STOCK_AND_SUPPLIES",
        "5251; Ubuntu Hardware;                                           VEHICLE_AND_EQUIPMENT",
        "7538; Fix-It Auto Repairs;                                       VEHICLE_AND_EQUIPMENT",
        "4511; Skyline Air;                                               TRAVEL_AND_ENTERTAINMENT",
        "7011; Garden Route Lodge;                                        TRAVEL_AND_ENTERTAINMENT",
        "5812; Bo-Kaap Bistro;                                            TRAVEL_AND_ENTERTAINMENT",
        "0742; Paws Vet Clinic;                                           PROFESSIONAL_SERVICES",
        "5945; Toy Box Hobbies;                                           UNCATEGORISED",
        "null; Demo Staff Payroll | Salary staff wages;                   PAYROLL_AND_WAGES",
        "null; Mzansi Property Rentals | Monthly rent shop lease;         RENT_AND_PREMISES",
        "null; SARS | SARS VAT return payment;                            TAX_AND_LEVIES",
        "null; SARS | SARS PAYE and UIF;                                  TAX_AND_LEVIES",
        "null; Own account transfer | Own account transfer to savings;    TRANSFERS",
        "null; City of Demo Municipality | Electricity municipal account;  UTILITIES",
        "null; Shield Business Insurance | Business insurance premium;    INSURANCE",
        "null; Ubuntu Business Finance | Loan repayment;                  LOAN_REPAYMENTS",
        "null; Thandi Catering Co | Customer payment received;            SALES_REVENUE",
        "null; Demo Bank | Interest received;                             OTHER_INCOME",
        "null; Cash voucher purchase | Demo Cash Outlet 12;               CASH_WITHDRAWALS_AND_DEPOSITS",
        "null; Cash voucher redemption | Demo Fuel Forecourt Shop;        CASH_WITHDRAWALS_AND_DEPOSITS",
        "null; Card settlement batch;                                     SALES_REVENUE",
        "null; Counter sale - hardware;                                   SALES_REVENUE",
        "null; Acquirer fee;                                              BANK_FEES_AND_INTEREST",
        "null; Terminal rental fee;                                       BANK_FEES_AND_INTEREST",
        "null; Refund - returned item;                                    UNCATEGORISED"
    })
    void theSeededRulesCategoriseTheMockSourcesData(String mcc, String description, String expected) {
        Categorisation result = chain.categorise(new TransactionToCategorise(CUSTOMER, mcc, description));

        assertThat(result.categoryCode()).isEqualTo(new CategoryCode(expected));
        assertThat(result.rulesetVersion()).isEqualTo(1);
    }

    /** Last: the migration below stays applied. */
    @Test
    @Order(2)
    void aLaterMigrationThatChangesTheRulesRaisesTheVersion() {
        int applied = Flyway.configure()
                .configuration(flyway.getConfiguration())
                .locations("classpath:db/migration", "classpath:db/it-rules-change")
                .load()
                .migrate()
                .migrationsExecuted;

        Ruleset changed = rulesets.current();
        List<CategorisationStrategy> strategies =
                List.of(new MccStrategy(changed.mccMapping()), new KeywordStrategy(changed.keywordRules()));
        CategorisationChain changedChain = new CategorisationChain(strategies, changed.version());
        Categorisation toyStore = changedChain.categorise(new TransactionToCategorise(CUSTOMER, "5945", "Toy Box Hobbies"));
        TransactionToCategorise dividend = new TransactionToCategorise(CUSTOMER, null, "Dividend received");

        assertThat(applied).isEqualTo(1);
        assertThat(changed.version()).isEqualTo(2);
        assertThat(toyStore.categoryCode()).isEqualTo(new CategoryCode("STOCK_AND_SUPPLIES"));
        assertThat(toyStore.rulesetVersion()).isEqualTo(2);
        assertThat(chain.categorise(dividend).categoryCode()).as("before").isEqualTo(new CategoryCode("OTHER_INCOME"));
        assertThat(changedChain.categorise(dividend).categoryCode()).as("after").isEqualTo(CategoryCode.UNCATEGORISED);
    }

    /** Runs Flyway as the service configures it, with {@code seed} as the taxonomy migration. */
    private MigrateResult migrateWith(TaxonomySeed seed) {
        return Flyway.configure()
                .configuration(flyway.getConfiguration())
                .javaMigrations(seed)
                .load()
                .migrate();
    }

    /** The file with a group renamed, so that the repeatable seed runs again. */
    private static String incomeRenamed() {
        return read().replace("\"Income\"", "\"Revenue\"");
    }

    private int version() {
        return jdbc.sql("select version from ruleset_version").query(Integer.class).single();
    }

    private void seed(TaxonomySeed seed) throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            seed.migrate(new Context() {
                @Override
                public Configuration getConfiguration() {
                    return flyway.getConfiguration();
                }

                @Override
                public Connection getConnection() {
                    return connection;
                }
            });
        }
    }

    private static JsonNode tables() {
        return JsonMapper.shared().readTree(ADMIN.sql(TABLES_AS_FILE).query(String.class).single());
    }

    private static JsonNode file() {
        return groups(read());
    }

    private static JsonNode groups(String content) {
        return JsonMapper.shared().readTree(content).get("groups");
    }

    private static String read() {
        try (InputStream in = RulesMigrationIT.class.getClassLoader().getResourceAsStream(TaxonomySeed.RESOURCE)) {
            assertThat(in).as(TaxonomySeed.RESOURCE).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }
}
