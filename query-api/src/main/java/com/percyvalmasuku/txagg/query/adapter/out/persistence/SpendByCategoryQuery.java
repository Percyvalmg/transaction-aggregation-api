package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import com.percyvalmasuku.txagg.query.domain.DateRange;
import com.percyvalmasuku.txagg.query.domain.SpendByCategory;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * One customer's spend per currency and category, with the category's group (FR25, FR29; AD-13:
 * read endpoints call it directly). Group and category come from joining the daily rollups to the
 * taxonomy tables, by the rules of {@link SpendRollups}; the read model's transactions are never read.
 */
@Repository
public class SpendByCategoryQuery {

    private static final String LINES = """
            select r.currency,
                   g.code as group_code, g.name as group_name,
                   c.code as category_code, c.name as category_name,
                   sum(%s) as spend, sum(%s) as awaiting
            %s
             group by r.currency, g.position, g.code, g.name, c.position, c.code, c.name
             order by r.currency, g.position nulls last, c.position nulls last
            """.formatted(SpendRollups.SPEND, SpendRollups.AWAITING, SpendRollups.DEBITS);

    private final JdbcClient jdbc;

    public SpendByCategoryQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The lines of {@code customerId} within {@code range}, by currency code, then in the display
     * order of groups and categories; the line awaiting categorisation, without category, last.
     */
    public List<SpendByCategory.Line> lines(UUID customerId, DateRange range) {
        return SpendRollups.bind(jdbc.sql(LINES), customerId, range)
                .query((rs, row) -> new SpendByCategory.Line(
                        rs.getString("currency"),
                        rs.getString("group_code"),
                        rs.getString("group_name"),
                        rs.getString("category_code"),
                        rs.getString("category_name"),
                        rs.getBigDecimal("spend"),
                        rs.getBigDecimal("awaiting")))
                .list();
    }
}
