package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import org.springframework.jdbc.core.RowMapper;

/**
 * The one select every transaction view is read with, so the list and a single transaction cannot
 * drift apart: every read-model column, with the names of the category and its group (null while
 * pending), restricted to one customer.
 */
final class TransactionSelect {

    /** Ends with {@code where customer_id = :customerId}; callers append {@code and ...} conditions. */
    static final String OF_CUSTOMER = "select " + JdbcReadModelStore.COLUMNS + """
            , c.name as category_name, g.code as group_code, g.name as group_name
              from read_transaction
              left join category c on c.code = category_code
              left join category_group g on g.code = c.group_code
             where customer_id = :customerId""";

    /** Maps a row of {@link #OF_CUSTOMER}. */
    static final RowMapper<TransactionRow> ROW = (rs, _) -> new TransactionRow(JdbcReadModelStore.row(rs),
            rs.getString("category_name"), rs.getString("group_code"), rs.getString("group_name"));

    private TransactionSelect() {}
}
