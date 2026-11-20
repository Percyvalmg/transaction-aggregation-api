package com.percyvalmasuku.txagg.categoriser.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * What the rules may read of a transaction. It holds no {@code source} and no customer type, so no
 * rule can branch on either (FR17, AD-13).
 *
 * @param customerId the owner, for the per-customer merchant rules reserved ahead of the global
 *     rules (not built); no global rule reads it
 * @param mcc the merchant category code as given, such as {@code 0742}; null when the transaction
 *     has none
 * @param description the source's description; may be null
 */
public record TransactionToCategorise(UUID customerId, String mcc, String description) {

    public TransactionToCategorise {
        Objects.requireNonNull(customerId, "customerId");
    }

    /** Whether the transaction carries a merchant category code: a blank one counts as none. */
    public boolean hasMcc() {
        return mcc != null && !mcc.isBlank();
    }
}
