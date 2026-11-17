package com.percyvalmasuku.txagg.mocks.cashvoucher;

import java.math.BigDecimal;

/**
 * One record of the {@code CASH_VOUCHER} source, shaped as {@code CashVoucherEvent} in
 * {@code sources/cash-voucher.openapi.yaml}.
 *
 * @param voucherEventId unique across all customers of the source
 * @param seq position in the source's arrival order, shared by all customers, from 1
 * @param value positive decimal with exactly two decimal places, written as a JSON number
 * @param currencyCode ISO 4217 code
 * @param eventType {@code ISSUED} (money out) or {@code REDEEMED} (money in)
 * @param occurredAtEpochMs milliseconds since the Unix epoch
 * @param outlet where the voucher was issued or redeemed
 */
public record CashVoucherEvent(
        String voucherEventId,
        long seq,
        BigDecimal value,
        String currencyCode,
        EventType eventType,
        long occurredAtEpochMs,
        String outlet) {

    public enum EventType {
        ISSUED,
        REDEEMED
    }
}
