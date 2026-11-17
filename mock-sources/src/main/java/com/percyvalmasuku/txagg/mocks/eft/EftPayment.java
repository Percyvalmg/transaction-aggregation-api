package com.percyvalmasuku.txagg.mocks.eft;

/**
 * One record of the {@code EFT} source, shaped as {@code EftPayment} in
 * {@code sources/eft.openapi.yaml}.
 *
 * @param paymentId unique across all customers of the source
 * @param amount positive decimal string with two decimal places, in {@code currency}
 * @param currency ISO 4217 code
 * @param debitCreditIndicator {@code DR} (money out) or {@code CR} (money in)
 * @param valueDateTime local South African time, {@code yyyy-MM-dd'T'HH:mm:ss}, no offset
 * @param reference free-text payment reference
 * @param counterpartyName the other party to the payment
 */
public record EftPayment(
        String paymentId,
        String amount,
        String currency,
        Indicator debitCreditIndicator,
        String valueDateTime,
        String reference,
        String counterpartyName) {

    public enum Indicator {
        DR,
        CR
    }
}
