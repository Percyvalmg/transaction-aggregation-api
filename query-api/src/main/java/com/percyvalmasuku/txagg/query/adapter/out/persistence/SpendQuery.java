package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import com.percyvalmasuku.txagg.query.domain.DailySpend;
import com.percyvalmasuku.txagg.query.domain.DateRange;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import com.percyvalmasuku.txagg.query.domain.RollupKey;
import com.percyvalmasuku.txagg.query.domain.Spend;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The daily spend of one customer, for spend by period and by source (FR26, FR27, FR29; AD-13: read
 * endpoints call it directly), and the spend rule every spend query takes. It reads the daily
 * rollups only (AD-9), never the read model's transactions, joined to the taxonomy for
 * {@code excluded_from_spend} and the category's group.
 *
 * <p>The spend rule (Story 4.2) is written once, here: {@link #SPENDING_DEBITS} keeps the debits
 * that count, whether as spend or as awaiting categorisation, and {@link #SPEND} and
 * {@link #AWAITING} split them. Spend is a debit under a category that is not excluded from spend
 * ({@code UNCATEGORISED} counts, {@code TRANSFERS} does not); awaiting categorisation is a debit under
 * the pending marker, which joins to no category. Credits are never in either. {@link SpendByCategoryQuery} builds on the same fragments, so the three spend
 * endpoints cannot disagree.
 */
@Repository
public class SpendQuery {

    /**
     * The rollups of {@code :customerId} between {@code :from} and {@code :to} that count toward spend
     * or awaiting categorisation, as {@code r}, with category {@code c} and group {@code g} (both null
     * under the pending marker); bind them with {@link #bindRule}. Every other category code is one of
     * the taxonomy, and each join is on a primary key, so the joins neither lose nor repeat a rollup.
     */
    static final String SPENDING_DEBITS = """
              from daily_rollup r
              left join category c on c.code = r.category_code
              left join category_group g on g.code = c.group_code
             where r.customer_id = :customerId and r.business_date between :from and :to
               and r.direction = :debit and c.excluded_from_spend is not true
            """;

    /** The spend among {@link #SPENDING_DEBITS}: zero, never null, when there is none. */
    static final String SPEND = "coalesce(sum(r.amount) filter (where r.category_code <> :pending), 0)";

    /** The debits awaiting categorisation among {@link #SPENDING_DEBITS}: zero, never null, when none. */
    static final String AWAITING = "coalesce(sum(r.amount) filter (where r.category_code = :pending), 0)";

    private static final String DAILY_SPEND = "select r.currency, r.business_date, r.source, "
            + SPEND + " as spend, " + AWAITING + " as awaiting"
            + SPENDING_DEBITS
            + " group by r.currency, r.business_date, r.source";

    private final JdbcClient jdbc;

    public SpendQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The spend of {@code customerId} per currency, business date and source within {@code range}. */
    public List<DailySpend> dailySpend(UUID customerId, DateRange range) {
        return bindRule(jdbc.sql(DAILY_SPEND), customerId, range)
                .query((rs, row) -> new DailySpend(
                        rs.getString("currency"),
                        rs.getObject("business_date", LocalDate.class),
                        ReadTransaction.Source.valueOf(rs.getString("source")),
                        new Spend(rs.getBigDecimal("spend"), rs.getBigDecimal("awaiting"))))
                .list();
    }

    /** The parameters of {@link #SPENDING_DEBITS}, {@link #SPEND} and {@link #AWAITING}. */
    static JdbcClient.StatementSpec bindRule(JdbcClient.StatementSpec statement, UUID customerId, DateRange range) {
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(range, "range");
        return statement
                .param("customerId", customerId)
                .param("from", range.from())
                .param("to", range.to())
                .param("debit", ReadTransaction.Direction.DEBIT.name())
                .param("pending", RollupKey.PENDING);
    }
}
