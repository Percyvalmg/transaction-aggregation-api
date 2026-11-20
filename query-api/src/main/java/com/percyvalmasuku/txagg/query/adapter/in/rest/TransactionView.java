package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.percyvalmasuku.txagg.query.adapter.out.persistence.TransactionRow;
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
 * @param categorisationStatus {@code PENDING} while awaiting categorisation, {@code CATEGORISED} by
 *     the rules (with category {@code UNCATEGORISED} when no rule matched), {@code OVERRIDDEN} by the customer
 * @param category null exactly while {@code PENDING}; never {@code UNCATEGORISED} then
 * @param group the category's group; null exactly while {@code PENDING}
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
        @Schema(description = "PENDING while awaiting categorisation (no category); CATEGORISED by the"
                        + " rules, with category UNCATEGORISED when no rule matched; OVERRIDDEN by the customer.")
                CategorisationStatus categorisationStatus,
        @Schema(types = {"object", "null"}, description = "The category's code and display name. Null while"
                        + " PENDING, never UNCATEGORISED then.")
                CategoryView category,
        @Schema(types = {"object", "null"}, description = "The category's group: its code and display name."
                        + " Null while PENDING.")
                CategoryView group) {

    private static final int MIN_DECIMALS = 2;

    /** The view of {@code listed}, its time at the offset of {@code businessZone}. */
    public static TransactionView of(TransactionRow listed, ZoneId businessZone) {
        ReadTransaction row = listed.transaction();
        boolean categorised = row.categoryCode() != null;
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
                categorised ? new CategoryView(row.categoryCode(), listed.categoryName()) : null,
                categorised ? new CategoryView(listed.groupCode(), listed.groupName()) : null);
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
