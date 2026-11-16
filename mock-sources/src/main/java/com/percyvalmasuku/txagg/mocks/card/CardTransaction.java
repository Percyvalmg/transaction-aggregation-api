package com.percyvalmasuku.txagg.mocks.card;

/**
 * One record of the {@code CARD} source, shaped as {@code CardTransaction} in
 * {@code sources/card.openapi.yaml}.
 *
 * @param transactionId unique across all customers of the source
 * @param amountMinor positive amount in minor units of {@code currency}
 * @param currency ISO 4217 code
 * @param type {@code PURCHASE} (debit) or {@code REFUND} (credit)
 * @param transactedAt ISO 8601 in UTC with the {@code Z} designator
 * @param merchantName synthetic merchant
 * @param mcc four-character merchant category code, leading zeros kept
 * @param maskedCard {@code XXXX-XXXX-XXXX-1234}; never a full card number
 */
public record CardTransaction(
        String transactionId,
        long amountMinor,
        String currency,
        Type type,
        String transactedAt,
        String merchantName,
        String mcc,
        String maskedCard) {

    public enum Type {
        PURCHASE,
        REFUND
    }
}
