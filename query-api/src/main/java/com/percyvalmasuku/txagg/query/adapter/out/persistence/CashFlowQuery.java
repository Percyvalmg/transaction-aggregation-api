package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import com.percyvalmasuku.txagg.query.domain.DailyTotal;
import com.percyvalmasuku.txagg.query.domain.DateRange;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The daily money in and out of one customer, for cash flow (FR28; AD-13: read endpoints call it
 * directly). It reads the daily rollups only (AD-9), never the read model's transactions: every
 * rollup counts, whatever its source or category, the pending marker included. Served by the
 * rollups' primary key, which leads with the customer and the business date.
 */
@Repository
public class CashFlowQuery {

    private static final String DAILY_TOTALS = """
            select currency, business_date, direction, sum(amount) as amount
              from daily_rollup
             where customer_id = :customerId and business_date between :from and :to
             group by currency, business_date, direction
            """;

    private final JdbcClient jdbc;

    public CashFlowQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The totals of {@code customerId} per currency, business date and direction within {@code range}. */
    public List<DailyTotal> dailyTotals(UUID customerId, DateRange range) {
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(range, "range");
        return jdbc.sql(DAILY_TOTALS)
                .param("customerId", customerId)
                .param("from", range.from())
                .param("to", range.to())
                .query((rs, row) -> new DailyTotal(
                        rs.getString("currency"),
                        rs.getObject("business_date", LocalDate.class),
                        ReadTransaction.Direction.valueOf(rs.getString("direction")),
                        rs.getBigDecimal("amount")))
                .list();
    }
}
