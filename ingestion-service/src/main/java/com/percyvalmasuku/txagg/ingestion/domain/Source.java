package com.percyvalmasuku.txagg.ingestion.domain;

/** The four transaction sources (FR1). Stored by name in the {@code source} columns. */
public enum Source {
    CARD,
    EFT,
    CASH_VOUCHER,
    POS
}
