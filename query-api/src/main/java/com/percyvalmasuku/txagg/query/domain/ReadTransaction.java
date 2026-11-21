package com.percyvalmasuku.txagg.query.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * One row of the read model: the canonical transaction as ingested, its business date, and where
 * it stands in categorisation. Immutable; a change is a new instance applied through the
 * application's {@code ApplyTransition}. Every invariant of the {@code read_transaction} table is
 * checked here first, so an invalid value never reaches the database.
 *
 * @param amount positive, at most 15 integer digits; held at scale 4 ({@code numeric(19,4)})
 * @param currency ISO 4217 code, three upper-case letters
 * @param transactedAt the instant of the transaction, UTC
 * @param businessDate {@code transactedAt} in the business zone, by {@link BusinessDate#of}
 * @param mcc merchant category code (ISO 18245), four digits; card only, otherwise null
 * @param maskedCardRef {@code ****1234}, or null
 * @param categoryCode a taxonomy code in upper snake case; null exactly when {@code status} is
 *     {@link CategorisationStatus#PENDING}
 * @param rulesetVersion the positive version of the rule set that categorised it; required when
 *     {@code status} is {@link CategorisationStatus#CATEGORISED}, otherwise possibly null
 * @param overriddenAt when the customer last chose the category; set exactly when {@code status} is
 *     {@link CategorisationStatus#OVERRIDDEN}
 */
public record ReadTransaction(
        UUID transactionId,
        UUID customerId,
        Source source,
        String sourceTxnId,
        BigDecimal amount,
        String currency,
        Direction direction,
        Instant transactedAt,
        LocalDate businessDate,
        String description,
        String mcc,
        String maskedCardRef,
        String categoryCode,
        CategorisationStatus status,
        Integer rulesetVersion,
        Instant overriddenAt) {

    /** The scale of {@code numeric(19,4)}. */
    public static final int AMOUNT_SCALE = 4;

    /** The range of PostgreSQL {@code timestamptz}: 4713 BC to 294276 AD. */
    public static final Instant EARLIEST = Instant.parse("-4713-11-24T00:00:00Z");

    public static final Instant LATEST = Instant.parse("+294276-12-31T23:59:59.999999Z");

    private static final int AMOUNT_INTEGER_DIGITS = 15;
    private static final Pattern CURRENCY_CODE = Pattern.compile("[A-Z]{3}");
    private static final Pattern MCC_DIGITS = Pattern.compile("\\d{4}");
    private static final Pattern MASKED_CARD_REF = Pattern.compile("\\*{4}\\d{4}");
    /** The taxonomy's code format (AD-8), as {@code category_code_ck} of the taxonomy table. */
    private static final Pattern CATEGORY_CODE = Pattern.compile("[A-Z][A-Z0-9]*+(?:_[A-Z0-9]++)*+");

    /** The source system, as in the {@code CanonicalTransaction} contract. */
    public enum Source { CARD, EFT, CASH_VOUCHER, POS }

    /** Money in ({@code CREDIT}) or out ({@code DEBIT}) of the customer's account. */
    public enum Direction { CREDIT, DEBIT }

    /** @throws IllegalArgumentException when any field breaks an invariant of the read model */
    public ReadTransaction {
        require(transactionId, "transactionId");
        require(customerId, "customerId");
        require(source, "source");
        require(sourceTxnId, "sourceTxnId");
        require(amount, "amount");
        require(currency, "currency");
        require(direction, "direction");
        require(transactedAt, "transactedAt");
        require(businessDate, "businessDate");
        require(description, "description");
        require(status, "status");
        if (sourceTxnId.isBlank()) {
            throw new IllegalArgumentException("sourceTxnId must not be blank");
        }
        // PostgreSQL text holds no NUL and timestamptz no instant outside its range: a value the
        // database would refuse is refused here, so the event is dead-lettered, not retried forever.
        requireNoNul(sourceTxnId, "sourceTxnId");
        requireNoNul(description, "description");
        if (transactedAt.isBefore(EARLIEST) || transactedAt.isAfter(LATEST)) {
            throw new IllegalArgumentException("transactedAt is outside the range the read model can store");
        }
        amount = amount(amount);
        if (!CURRENCY_CODE.matcher(currency).matches()) {
            throw new IllegalArgumentException("currency must be three upper-case letters");
        }
        if (mcc != null && !MCC_DIGITS.matcher(mcc).matches()) {
            throw new IllegalArgumentException("mcc must be four digits");
        }
        if (maskedCardRef != null && !MASKED_CARD_REF.matcher(maskedCardRef).matches()) {
            throw new IllegalArgumentException("maskedCardRef must be four asterisks and four digits");
        }
        requireCategorisation(status, categoryCode, rulesetVersion, overriddenAt);
    }

    /** The invariants of where the transaction stands in categorisation. */
    private static void requireCategorisation(
            CategorisationStatus status, String categoryCode, Integer rulesetVersion, Instant overriddenAt) {
        if ((status == CategorisationStatus.PENDING) != (categoryCode == null)) {
            throw new IllegalArgumentException("a category is set exactly when the status is not PENDING");
        }
        if (categoryCode != null && !CATEGORY_CODE.matcher(categoryCode).matches()) {
            throw new IllegalArgumentException("categoryCode must be upper snake case");
        }
        if (rulesetVersion != null && rulesetVersion < 1) {
            throw new IllegalArgumentException("rulesetVersion must be positive");
        }
        if (status == CategorisationStatus.CATEGORISED && rulesetVersion == null) {
            throw new IllegalArgumentException("a categorised transaction has a rulesetVersion");
        }
        if ((status == CategorisationStatus.OVERRIDDEN) != (overriddenAt != null)) {
            throw new IllegalArgumentException("overriddenAt is set exactly when the status is OVERRIDDEN");
        }
    }

    /**
     * A transaction as it is first seen by the read model: awaiting categorisation, no category and
     * no rule set, its business date computed in {@code businessZone}.
     *
     * @throws IllegalArgumentException when any field breaks an invariant of the read model
     */
    public static ReadTransaction pending(
            UUID transactionId,
            UUID customerId,
            Source source,
            String sourceTxnId,
            BigDecimal amount,
            String currency,
            Direction direction,
            Instant transactedAt,
            String description,
            String mcc,
            String maskedCardRef,
            ZoneId businessZone) {
        require(transactedAt, "transactedAt");
        require(businessZone, "businessZone");
        return new ReadTransaction(
                transactionId, customerId, source, sourceTxnId, amount, currency, direction, transactedAt,
                BusinessDate.of(transactedAt, businessZone), description, mcc, maskedCardRef,
                null, CategorisationStatus.PENDING, null, null);
    }

    /**
     * This transaction categorised by the rule set: the same transaction with {@code categoryCode},
     * status {@code CATEGORISED} and {@code rulesetVersion}, whatever it held before.
     *
     * @throws IllegalArgumentException when the code or version breaks an invariant of the read model
     */
    public ReadTransaction categorised(String categoryCode, int rulesetVersion) {
        require(categoryCode, "categoryCode");
        return new ReadTransaction(
                transactionId, customerId, source, sourceTxnId, amount, currency, direction, transactedAt,
                businessDate, description, mcc, maskedCardRef, categoryCode, CategorisationStatus.CATEGORISED,
                rulesetVersion, null);
    }

    /**
     * This transaction with the category the customer chose at {@code at}: status {@code OVERRIDDEN},
     * the rule set's version kept, whatever it held before.
     *
     * @throws IllegalArgumentException when the code breaks an invariant of the read model
     */
    public ReadTransaction overridden(String categoryCode, Instant at) {
        require(categoryCode, "categoryCode");
        require(at, "at");
        return new ReadTransaction(
                transactionId, customerId, source, sourceTxnId, amount, currency, direction, transactedAt,
                businessDate, description, mcc, maskedCardRef, categoryCode, CategorisationStatus.OVERRIDDEN,
                rulesetVersion, at);
    }

    private static BigDecimal amount(BigDecimal amount) {
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        BigDecimal scaled;
        try {
            scaled = amount.setScale(AMOUNT_SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("amount must have at most " + AMOUNT_SCALE + " decimal places", e);
        }
        if (scaled.precision() - scaled.scale() > AMOUNT_INTEGER_DIGITS) {
            throw new IllegalArgumentException("amount must have at most " + AMOUNT_INTEGER_DIGITS + " integer digits");
        }
        return scaled;
    }

    private static void requireNoNul(String value, String name) {
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(name + " must not contain a NUL character");
        }
    }

    private static void require(Object value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " is required");
        }
    }

    /** Never prints the description or the card reference (NFR5). */
    @Override
    public String toString() {
        return "ReadTransaction[transactionId=" + transactionId + ", customerId=" + customerId
                + ", source=" + source + ", status=" + status + "]";
    }
}
