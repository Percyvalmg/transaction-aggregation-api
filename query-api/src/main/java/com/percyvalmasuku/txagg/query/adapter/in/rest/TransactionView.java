package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.percyvalmasuku.txagg.query.domain.CategorisationStatus;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * One transaction as the API shows it. Nulls are written, not omitted.
 *
 * @param amount positive decimal string, at least two decimals ({@code 150.00}, {@code 12.3456})
 * @param transactedAt ISO 8601 with the offset of the business zone
 * @param category null until the transaction is categorised
 * @param group null until the transaction is categorised
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record TransactionView(
        UUID id,
        ReadTransaction.Source source,
        @Schema(type = "string", format = "decimal", example = "150.00") String amount,
        @Schema(example = "ZAR") String currency,
        ReadTransaction.Direction direction,
        @Schema(type = "string", format = "date-time", example = "2026-11-17T01:30:00+02:00") String transactedAt,
        String description,
        @Schema(types = {"string", "null"}, example = "****1234") String maskedCardRef,
        CategorisationStatus categorisationStatus,
        @Schema(types = {"object", "null"}, description = "Null until the transaction is categorised.")
                CategoryView category,
        @Schema(types = {"object", "null"}, description = "Null until the transaction is categorised.")
                CategoryView group) {

    private static final int MIN_DECIMALS = 2;

    /** The view of {@code row}, its time at the offset of {@code businessZone}. */
    public static TransactionView of(ReadTransaction row, ZoneId businessZone) {
        return new TransactionView(
                row.transactionId(),
                row.source(),
                amount(row.amount()),
                row.currency(),
                row.direction(),
                DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(row.transactedAt().atZone(businessZone).toOffsetDateTime()),
                row.description(),
                row.maskedCardRef(),
                row.status(),
                null,
                null);
    }

    /** Trailing zeros stripped, but never fewer than two decimals; never in exponent notation. */
    static String amount(BigDecimal amount) {
        BigDecimal stripped = amount.stripTrailingZeros();
        if (stripped.scale() < MIN_DECIMALS) {
            stripped = stripped.setScale(MIN_DECIMALS);
        }
        return stripped.toPlainString();
    }
}
