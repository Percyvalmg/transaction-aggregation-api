package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The transaction list of one customer by keyset (AD-13: read endpoints call it directly): newest
 * first by {@code transacted_at} then {@code transaction_id}, both descending, served by the index
 * of {@code V2__transaction_list_index.sql}. A page starts strictly after the last row of the
 * previous one, so rows arriving between pages neither repeat nor shift a row.
 */
@Repository
public class TransactionListQuery {

    private final JdbcClient jdbc;

    public TransactionListQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Where the previous page ended: its last row's time and id. */
    public record After(Instant transactedAt, UUID transactionId) {
        public After {
            Objects.requireNonNull(transactedAt, "transactedAt");
            Objects.requireNonNull(transactionId, "transactionId");
        }
    }

    /**
     * @param rows at most {@code limit} rows of the customer, with their category and group names
     * @param more true when at least one further row follows the last one
     */
    public record Slice(List<TransactionRow> rows, boolean more) {}

    /** Every read-model column, with the names of the category and its group (null while pending). */
    private static final String SELECT = "select " + JdbcReadModelStore.COLUMNS + """
            , c.name as category_name, g.code as group_code, g.name as group_name
              from read_transaction
              left join category c on c.code = category_code
              left join category_group g on g.code = c.group_code
             where customer_id = :customerId""";
    private static final String ORDER = " order by transacted_at desc, transaction_id desc limit :fetch";
    private static final String FIRST_PAGE = SELECT + ORDER;
    private static final String NEXT_PAGE =
            SELECT + " and (transacted_at, transaction_id) < (:afterAt, :afterId)" + ORDER;

    /**
     * Up to {@code limit} rows of {@code customerId} after {@code after}, or from the newest when it
     * is null.
     */
    public Slice list(UUID customerId, After after, int limit) {
        Objects.requireNonNull(customerId, "customerId");
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be positive");
        }
        JdbcClient.StatementSpec statement = jdbc.sql(after == null ? FIRST_PAGE : NEXT_PAGE)
                .param("customerId", customerId)
                .param("fetch", limit + 1);
        if (after != null) {
            statement = statement
                    .param("afterAt", after.transactedAt().atOffset(ZoneOffset.UTC))
                    .param("afterId", after.transactionId());
        }
        List<TransactionRow> rows = statement.query((rs, row) -> new TransactionRow(
                        JdbcReadModelStore.row(rs), rs.getString("category_name"), rs.getString("group_code"),
                        rs.getString("group_name")))
                .list();
        boolean more = rows.size() > limit;
        return new Slice(more ? rows.subList(0, limit) : rows, more);
    }
}
