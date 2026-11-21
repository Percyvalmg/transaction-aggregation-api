package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Aggregate endpoints read the daily rollups only (AD-9): the query class of each one names
 * {@code daily_rollup} and never {@code read_transaction}, nor reuses the read model's queries.
 * Stories 4.2 and 4.3 add their query classes here.
 */
class AggregateQueriesTest {

    static List<Class<?>> aggregateQueries() {
        return List.of(CashFlowQuery.class, SpendQuery.class);
    }

    @ParameterizedTest
    @MethodSource("aggregateQueries")
    void readsTheDailyRollupsAndNeverTheReadModel(Class<?> query) throws Exception {
        Path source = Path.of("src/main/java", query.getName().replace('.', '/') + ".java");

        String text = Files.readString(source);

        assertThat(text).contains("from daily_rollup")
                .doesNotContain("read_transaction")
                .doesNotContain(JdbcReadModelStore.class.getSimpleName())
                .doesNotContain(TransactionListQuery.class.getSimpleName());
    }
}
