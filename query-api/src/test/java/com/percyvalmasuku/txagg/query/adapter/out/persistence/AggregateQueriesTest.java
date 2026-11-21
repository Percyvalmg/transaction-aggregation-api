package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Aggregate endpoints read the daily rollups only (AD-9): the query class of each one names
 * {@code daily_rollup}, itself or through {@link SpendQuery}, and never {@code read_transaction},
 * nor reuses the read model's queries. Stories 4.2 and 4.3 add their query classes here.
 */
class AggregateQueriesTest {

    static List<Class<?>> aggregateQueries() {
        return List.of(CashFlowQuery.class, SpendQuery.class);
    }

    /** Other spend queries take the rollups, and the spend rule, from {@link SpendQuery}. */
    static List<Class<?>> spendQueries() {
        return List.of(SpendByCategoryQuery.class);
    }

    @ParameterizedTest
    @MethodSource("aggregateQueries")
    void readsTheDailyRollupsAndNeverTheReadModel(Class<?> query) throws Exception {
        String text = source(query);

        assertThat(text).contains("from daily_rollup")
                .doesNotContain("read_transaction")
                .doesNotContain(JdbcReadModelStore.class.getSimpleName())
                .doesNotContain(TransactionListQuery.class.getSimpleName());
    }

    @ParameterizedTest
    @MethodSource("spendQueries")
    void takesTheSpendRuleFromSpendQuery(Class<?> query) throws Exception {
        assertThat(source(query)).contains("SpendQuery.SPENDING_DEBITS", "SpendQuery.SPEND", "SpendQuery.AWAITING",
                        "SpendQuery.bindRule")
                .doesNotContain("read_transaction")
                .doesNotContain(JdbcReadModelStore.class.getSimpleName())
                .doesNotContain(TransactionListQuery.class.getSimpleName())
                .doesNotContain("excluded_from_spend")
                .doesNotContainPattern("(?<!SpendQuery\\.SPENDING_)DEBIT");
    }

    @Test
    void theSpendRuleJoinsTheDailyRollupsToTheTaxonomyTables() throws Exception {
        assertThat(source(SpendQuery.class)).contains("from daily_rollup r", "join category c",
                "join category_group g", "excluded_from_spend", "r.direction = :debit");
    }

    private static String source(Class<?> type) throws Exception {
        return Files.readString(Path.of("src/main/java", type.getName().replace('.', '/') + ".java"));
    }
}
