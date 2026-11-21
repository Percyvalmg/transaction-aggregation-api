package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import com.percyvalmasuku.txagg.query.domain.DateRange;
import com.percyvalmasuku.txagg.query.domain.RollupKey;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The spend rules (FR29, AD-9), written once for every spend query over the daily rollups:
 *
 * <ul>
 *   <li>spend is the {@code DEBIT} rollups under a category that is not {@code excluded_from_spend}
 *       (so not {@code TRANSFERS}); {@code UNCATEGORISED} counts;
 *   <li>awaiting categorisation is the {@code DEBIT} rollups under {@link RollupKey#PENDING}, inside
 *       no spend figure;
 *   <li>credits are in neither.
 * </ul>
 *
 * <p>A query selects from {@link #DEBITS}, which keeps only the rollups that count toward one of the
 * two (alias {@code r}, with category {@code c} and group {@code g}, both null under the pending
 * marker), sums {@link #SPEND} and {@link #AWAITING}, and binds its parameters with {@link #bind}.
 * Every other category code is one of the taxonomy (a foreign key of the read model), so the joins
 * lose no rollup.
 */
final class SpendRollups {

    /** The rollups of one customer's debits in a range that count toward spend or awaiting categorisation. */
    static final String DEBITS = """
              from daily_rollup r
              left join category c on c.code = r.category_code
              left join category_group g on g.code = c.group_code
             where r.customer_id = :customerId
               and r.business_date between :from and :to
               and r.direction = 'DEBIT'
               and (r.category_code = :pending or not c.excluded_from_spend)
            """;

    /** The amount of a rollup of {@link #DEBITS} that is spend. */
    static final String SPEND = "case when r.category_code = :pending then 0 else r.amount end";

    /** The amount of a rollup of {@link #DEBITS} that awaits categorisation. */
    static final String AWAITING = "case when r.category_code = :pending then r.amount else 0 end";

    private SpendRollups() {}

    /** {@code statement} with the parameters of {@link #DEBITS}, {@link #SPEND} and {@link #AWAITING}. */
    static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec statement, UUID customerId, DateRange range) {
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(range, "range");
        return statement
                .param("customerId", customerId)
                .param("from", range.from())
                .param("to", range.to())
                .param("pending", RollupKey.PENDING);
    }
}
