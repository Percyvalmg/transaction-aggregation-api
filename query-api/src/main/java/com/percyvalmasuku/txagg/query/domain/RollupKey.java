package com.percyvalmasuku.txagg.query.domain;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.Objects;
import java.util.UUID;

/**
 * The key of one daily rollup (AD-9): one customer's transactions of one business date, currency,
 * source and direction, under one category, or under {@link #PENDING} while awaiting categorisation.
 *
 * @param category a taxonomy code, or {@link #PENDING}
 */
public record RollupKey(
        UUID customerId,
        LocalDate businessDate,
        String currency,
        ReadTransaction.Source source,
        ReadTransaction.Direction direction,
        String category) implements Comparable<RollupKey> {

    /**
     * Where amounts awaiting categorisation are held. Not a category: no taxonomy code is lower case
     * or holds parentheses, so it never collides with one and never joins to the taxonomy.
     */
    public static final String PENDING = "(pending)";

    /** One fixed order of keys, so that two transactions writing the same keys lock them alike. */
    private static final Comparator<RollupKey> ORDER = Comparator.comparing(RollupKey::customerId)
            .thenComparing(RollupKey::businessDate)
            .thenComparing(RollupKey::currency)
            .thenComparing(RollupKey::source)
            .thenComparing(RollupKey::direction)
            .thenComparing(RollupKey::category);

    public RollupKey {
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(businessDate, "businessDate");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(category, "category");
    }

    /** The rollup {@code transaction} counts toward: its stored business date, never one computed here. */
    public static RollupKey of(ReadTransaction transaction) {
        Objects.requireNonNull(transaction, "transaction");
        String category = transaction.status() == CategorisationStatus.PENDING
                ? PENDING
                : transaction.categoryCode();
        return new RollupKey(
                transaction.customerId(), transaction.businessDate(), transaction.currency(), transaction.source(),
                transaction.direction(), category);
    }

    @Override
    public int compareTo(RollupKey other) {
        return ORDER.compare(this, other);
    }
}
