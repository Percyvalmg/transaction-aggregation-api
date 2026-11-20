package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.query.adapter.out.persistence.TaxonomySeed;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The query-api copy of the taxonomy (AD-8) equals the taxonomy file of {@code contracts} in every
 * code, name, grouping, flag and position. The file is read here on its own, not through
 * {@link TaxonomySeed}, so a seeding bug cannot hide itself. Flyway runs as the service runs it.
 */
class TaxonomyMigrationIT {

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();
    private static final String FILE = "taxonomy/category-taxonomy.json";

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

    /** Every test leaves the tables as the service seeded them. */
    @AfterEach
    void restore() throws Exception {
        DATABASE.asAdmin("delete from query.category where code = 'EXTRA'");
        DATABASE.asAdmin("delete from query.category_group where code = 'EXTRA'");
        reseed();
        assertThat(tables()).isEqualTo(file(read(FILE)));
    }

    @Test
    void theTablesEqualTheFile() throws Exception {
        List<String> expected = file(read(FILE));

        assertThat(expected).hasSize(20);
        assertThat(tables()).containsExactlyElementsOf(expected);
    }

    @Test
    void theComparisonCatchesADifferenceInNameGroupingFlagOrOrder() throws Exception {
        List<String> expected = file(read(FILE));
        List<String> tampering = List.of(
                "update query.category set name = 'Rent' where code = 'RENT_AND_PREMISES'",
                "update query.category set group_code = 'FINANCIAL' where code = 'INSURANCE'",
                "update query.category set excluded_from_spend = true where code = 'UTILITIES'",
                "update query.category_group set name = 'Revenue' where code = 'INCOME'",
                "update query.category set position = 99 where code = 'SALES_REVENUE'");

        for (String tamper : tampering) {
            DATABASE.asAdmin(tamper);
            assertThat(tables()).as(tamper).isNotEqualTo(expected);
            reseed();
            assertThat(tables()).as("re-seeded after " + tamper).isEqualTo(expected);
        }
    }

    @Test
    void aStartWithAnUnchangedFileRunsNothing() {
        MigrateResult result = context.getBean(Flyway.class).migrate();

        assertThat(result.migrationsExecuted).isZero();
    }

    @Test
    void aChangedFileIsCopiedOnTheNextMigrate() throws Exception {
        String changed = read(FILE).replace("\"Rent & premises\"", "\"Rent, lease & premises\"");

        MigrateResult result = migrateWith(new TaxonomySeed(changed.getBytes(StandardCharsets.UTF_8)));

        assertThat(result.migrationsExecuted).isEqualTo(1);
        assertThat(tables()).containsExactlyElementsOf(file(changed));
        assertThat(DATABASE.asAdmin("select name from query.category where code = 'RENT_AND_PREMISES'"))
                .containsExactly("Rent, lease & premises");
    }

    @Test
    void aCategoryCodeTheFileNoLongerHasStopsTheMigrationAndChangesNothing() throws Exception {
        DATABASE.asAdmin("insert into query.category (code, group_code, name, excluded_from_spend, position)"
                + " values ('EXTRA', 'OPERATING', 'Extra', false, 21)");

        assertThatThrownBy(() -> migrateWith(utilitiesRenamed()))
                .hasStackTraceContaining("category holds codes")
                .hasStackTraceContaining("EXTRA");
        assertThat(DATABASE.asAdmin("select name from query.category where code = 'UTILITIES'"))
                .containsExactly("Utilities");
    }

    @Test
    void aGroupCodeTheFileNoLongerHasStopsTheMigrationAndChangesNothing() throws Exception {
        DATABASE.asAdmin("insert into query.category_group (code, name, position) values ('EXTRA', 'Extra', 8)");

        assertThatThrownBy(() -> migrateWith(utilitiesRenamed()))
                .hasStackTraceContaining("category_group holds codes")
                .hasStackTraceContaining("EXTRA");
        assertThat(DATABASE.asAdmin("select name from query.category where code = 'UTILITIES'"))
                .containsExactly("Utilities");
    }

    /** A changed file, so that the repeatable migration runs again. */
    private static TaxonomySeed utilitiesRenamed() {
        String changed = read(FILE).replace("Utilities", "Utilities and water");
        return new TaxonomySeed(changed.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Seeds again from the unchanged file. A repeatable migration runs again only when its checksum
     * changes, so its history rows are deleted first, as if the schema had never seen it.
     */
    private static void reseed() throws Exception {
        DATABASE.asAdmin("delete from query.flyway_schema_history"
                + " where version is null and description = 'taxonomy'");
        assertThat(migrateWith(new TaxonomySeed()).migrationsExecuted).isEqualTo(1);
    }

    /** Runs Flyway as the service configures it, with {@code seed} as the taxonomy migration. */
    private static MigrateResult migrateWith(TaxonomySeed seed) {
        return Flyway.configure()
                .configuration(context.getBean(Flyway.class).getConfiguration())
                .javaMigrations(seed)
                .load()
                .migrate();
    }

    /** One line per category: group code, group name, category code, name, flag; in display order. */
    private static List<String> tables() throws Exception {
        return DATABASE.asAdmin("""
                select g.code || '|' || g.name || '|' || c.code || '|' || c.name || '|' || c.excluded_from_spend
                  from query.category c join query.category_group g on g.code = c.group_code
                 order by g.position, c.position""");
    }

    /** The same lines from the file, in its order. */
    private static List<String> file(String content) {
        List<String> lines = new ArrayList<>();
        for (JsonNode group : JsonMapper.shared().readTree(content).get("groups")) {
            for (JsonNode category : group.get("categories")) {
                lines.add(String.join("|", group.get("code").asString(), group.get("name").asString(),
                        category.get("code").asString(), category.get("name").asString(),
                        String.valueOf(category.get("excludedFromSpend").asBoolean())));
            }
        }
        return lines;
    }

    private static String read(String resource) {
        try (InputStream in = TaxonomyMigrationIT.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as(resource + " on the classpath").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
