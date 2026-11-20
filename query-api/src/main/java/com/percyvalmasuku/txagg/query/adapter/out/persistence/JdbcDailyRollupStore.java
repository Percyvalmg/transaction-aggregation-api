package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import com.percyvalmasuku.txagg.query.application.DailyRollupStore;
import com.percyvalmasuku.txagg.query.domain.RollupChange;
import com.percyvalmasuku.txagg.query.domain.RollupKey;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The daily rollups on PostgreSQL (AD-9), in the caller's transaction. A gain is an upsert; a loss
 * is an update of the existing rollup, never an insert, since the table refuses a negative amount
 * even on an insert that would conflict. A rollup that reaches zero is deleted.
 */
@Repository
public class JdbcDailyRollupStore implements DailyRollupStore {

    private static final String KEY_MATCHES = """
             where customer_id = :customerId and business_date = :businessDate and currency = :currency
               and source = :source and direction = :direction and category_code = :category""";
    private static final String GAIN = """
            insert into daily_rollup (customer_id, business_date, currency, source, direction, category_code, amount)
            values (:customerId, :businessDate, :currency, :source, :direction, :category, :delta)
            on conflict on constraint daily_rollup_pk do update set amount = daily_rollup.amount + excluded.amount
            """;
    private static final String LOSS = "update daily_rollup set amount = amount + :delta " + KEY_MATCHES
            + " returning amount";
    private static final String REMOVE_EMPTY = "delete from daily_rollup " + KEY_MATCHES + " and amount = 0";

    private final JdbcClient jdbc;

    public JdbcDailyRollupStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void add(RollupChange change) {
        for (Map.Entry<RollupKey, BigDecimal> entry : change.deltas().entrySet()) {
            if (entry.getValue().signum() > 0) {
                bind(jdbc.sql(GAIN), entry.getKey()).param("delta", entry.getValue()).update();
            } else {
                lose(entry.getKey(), entry.getValue());
            }
        }
    }

    private void lose(RollupKey key, BigDecimal delta) {
        Optional<BigDecimal> left = bind(jdbc.sql(LOSS), key).param("delta", delta)
                .query(BigDecimal.class)
                .optional();
        if (left.isEmpty()) {
            throw new IllegalStateException("no rollup to take an amount from: " + key);
        }
        if (left.get().signum() == 0) {
            bind(jdbc.sql(REMOVE_EMPTY), key).update();
        }
    }

    private static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec statement, RollupKey key) {
        return statement
                .param("customerId", key.customerId())
                .param("businessDate", key.businessDate())
                .param("currency", key.currency())
                .param("source", key.source().name())
                .param("direction", key.direction().name())
                .param("category", key.category());
    }
}
