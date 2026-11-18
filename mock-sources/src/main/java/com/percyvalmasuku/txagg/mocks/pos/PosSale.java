package com.percyvalmasuku.txagg.mocks.pos;

/**
 * One record of the {@code POS} source, shaped as {@code PosSale} in
 * {@code sources/pos.openapi.yaml}.
 *
 * @param saleId unique across all customers of the source
 * @param signedAmount signed decimal string with exactly two decimal places, never zero: positive
 *     is money in (credit), negative is money out (debit)
 * @param currency ISO 4217 code
 * @param timestamp ISO 8601 with the {@code +02:00} offset, whole seconds
 * @param terminalId the terminal that recorded the sale
 * @param itemSummary what was sold, settled or refunded
 */
public record PosSale(
        String saleId,
        String signedAmount,
        String currency,
        String timestamp,
        String terminalId,
        String itemSummary) {}
