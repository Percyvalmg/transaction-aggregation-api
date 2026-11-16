package com.percyvalmasuku.txagg.ingestion.domain;

import java.util.Objects;

/** The result of normalising one source record: a canonical transaction or a rejection. */
public sealed interface Normalisation {

    /** The record is valid and becomes this canonical transaction. */
    record Accepted(CanonicalTransaction transaction) implements Normalisation {
        public Accepted {
            Objects.requireNonNull(transaction, "transaction");
        }
    }

    /**
     * The record is skipped.
     *
     * @param sourceTxnId the source's transaction id, null when the record has none
     */
    record Rejected(String sourceTxnId, RejectionReason reason) implements Normalisation {
        public Rejected {
            Objects.requireNonNull(reason, "reason");
        }
    }
}
