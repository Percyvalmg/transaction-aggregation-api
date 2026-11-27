package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import com.percyvalmasuku.txagg.query.domain.CategorisationStatus;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction.Direction;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction.Source;
import java.math.BigDecimal;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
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
 *
 * <p>A {@link Filter} narrows the list (FR22). Its predicates are part of one constant SQL text, each
 * {@code (:x is null or ...)} with {@code :x} bound as a typed parameter, null when the filter is not
 * given; nothing is concatenated at runtime. A business-date range is served by the index of
 * {@code V7__transaction_filter_indexes.sql}, a category by its keyset-ordered one; the other filters
 * are applied during the keyset scan. A search (FR23, ADR 0017) is an {@code ILIKE} substring match on
 * the description, its pattern bound as one parameter; no index serves it yet, the customer filter
 * narrows the scan, and a {@code pg_trgm} index is the production path.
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
     * What a list is narrowed to; every component is optional (null) and all given ones hold together.
     *
     * @param from the earliest business date, inclusive
     * @param to the latest business date, inclusive
     * @param categoryCode the category; a pending row has none, so never matches
     * @param groupCode the group of the category; a pending row has none, so never matches
     * @param source the source system
     * @param direction money in or out
     * @param status where the row stands in categorisation
     * @param minAmount the least amount (the magnitude), inclusive
     * @param maxAmount the greatest amount (the magnitude), inclusive
     * @param search text the description contains, ignoring case; {@code %}, {@code _} and {@code \}
     *     in it match themselves (ADR 0017)
     */
    public record Filter(
            LocalDate from,
            LocalDate to,
            String categoryCode,
            String groupCode,
            Source source,
            Direction direction,
            CategorisationStatus status,
            BigDecimal minAmount,
            BigDecimal maxAmount,
            String search) {

        /** No filter: the whole list. */
        public static final Filter NONE = new Filter(null, null, null, null, null, null, null, null, null, null);
    }

    /**
     * @param rows at most {@code limit} rows of the customer, with their category and group names
     * @param more true when at least one further row follows the last one
     */
    public record Slice(List<TransactionRow> rows, boolean more) {}

    /** The shared select for one customer, narrowed by every filter; a filter left null matches all. */
    private static final String SELECT = TransactionSelect.OF_CUSTOMER + """

               and (cast(:fromDate as date) is null or business_date >= cast(:fromDate as date))
               and (cast(:toDate as date) is null or business_date <= cast(:toDate as date))
               and (cast(:categoryCode as text) is null or category_code = cast(:categoryCode as text))
               and (cast(:groupCode as text) is null or c.group_code = cast(:groupCode as text))
               and (cast(:source as text) is null or source = cast(:source as text))
               and (cast(:direction as text) is null or direction = cast(:direction as text))
               and (cast(:status as text) is null or categorisation_status = cast(:status as text))
               and (cast(:minAmount as numeric) is null or amount >= cast(:minAmount as numeric))
               and (cast(:maxAmount as numeric) is null or amount <= cast(:maxAmount as numeric))
               and (cast(:search as text) is null or description ilike cast(:search as text) escape '\\')""";
    private static final String ORDER = " order by transacted_at desc, transaction_id desc limit :fetch";
    private static final String FIRST_PAGE = SELECT + ORDER;
    private static final String NEXT_PAGE =
            SELECT + " and (transacted_at, transaction_id) < (:afterAt, :afterId)" + ORDER;

    /**
     * Up to {@code limit} rows of {@code customerId} matching {@code filter}, after {@code after}, or
     * from the newest when it is null.
     */
    public Slice list(UUID customerId, Filter filter, After after, int limit) {
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(filter, "filter");
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be positive");
        }
        JdbcClient.StatementSpec statement = jdbc.sql(after == null ? FIRST_PAGE : NEXT_PAGE)
                .param("customerId", customerId)
                .param("fetch", limit + 1)
                .param("fromDate", filter.from(), Types.DATE)
                .param("toDate", filter.to(), Types.DATE)
                .param("categoryCode", filter.categoryCode(), Types.VARCHAR)
                .param("groupCode", filter.groupCode(), Types.VARCHAR)
                .param("source", name(filter.source()), Types.VARCHAR)
                .param("direction", name(filter.direction()), Types.VARCHAR)
                .param("status", name(filter.status()), Types.VARCHAR)
                .param("minAmount", filter.minAmount(), Types.NUMERIC)
                .param("maxAmount", filter.maxAmount(), Types.NUMERIC)
                .param("search", containsPattern(filter.search()), Types.VARCHAR);
        if (after != null) {
            statement = statement
                    .param("afterAt", after.transactedAt().atOffset(ZoneOffset.UTC))
                    .param("afterId", after.transactionId());
        }
        List<TransactionRow> rows = statement.query(TransactionSelect.ROW).list();
        boolean more = rows.size() > limit;
        return new Slice(more ? rows.subList(0, limit) : rows, more);
    }

    /**
     * The {@code ILIKE} pattern of the descriptions containing {@code text}: the text between two
     * {@code %}, its own {@code \}, {@code %} and {@code _} escaped with {@code \} so they match
     * themselves; null for null.
     */
    static String containsPattern(String text) {
        if (text == null) {
            return null;
        }
        return "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    private static String name(Enum<?> value) {
        return value == null ? null : value.name();
    }
}
