package com.percyvalmasuku.txagg.query.adapter.out.persistence;

import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.util.Objects;

/**
 * A read-model transaction with the display names of its category and group, resolved from the
 * taxonomy copy (AD-8: only query-api resolves names). The names and group are null exactly when
 * the transaction has no category, that is while it is {@code PENDING}.
 *
 * @param categoryName the display name of {@code transaction.categoryCode()}
 * @param groupCode the code of the category's group
 * @param groupName the display name of that group
 */
public record TransactionRow(ReadTransaction transaction, String categoryName, String groupCode, String groupName) {

    public TransactionRow {
        Objects.requireNonNull(transaction, "transaction");
        boolean named = categoryName != null && groupCode != null && groupName != null;
        if (named != (transaction.categoryCode() != null)) {
            throw new IllegalArgumentException("names are resolved exactly when there is a category");
        }
    }
}
