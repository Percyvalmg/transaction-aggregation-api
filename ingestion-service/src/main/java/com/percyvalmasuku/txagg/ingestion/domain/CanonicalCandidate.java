package com.percyvalmasuku.txagg.ingestion.domain;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * One source record as an adapter hands it over: the source's own shape already mapped onto the
 * canonical fields, but not yet checked. {@link #normalise} holds every normalisation rule in one
 * place, so the four adapters cannot apply them differently.
 *
 * <p>An adapter maps only what is specific to its source: which field holds the id, how direction
 * is expressed, minor units to a decimal, and which zone its local timestamps are in.
 *
 * @param sourceTxnId the source's transaction id
 * @param amount the absolute amount as decimal text, in major units of {@code currency}
 * @param currency ISO 4217 code
 * @param direction the direction the source expressed
 * @param transactedAt the transaction time as the source gave it: ISO 8601 with {@code Z} or an
 *     offset, ISO 8601 local date-time (read in {@code localZone}), or epoch milliseconds
 * @param localZone the zone of a timestamp without offset; null when the source always sends one
 * @param description free text; never logged
 * @param mcc merchant category code (ISO 18245), four digits, or null
 * @param maskedCardRef {@code ****1234}, or null; never logged
 */
public record CanonicalCandidate(
        String sourceTxnId,
        String amount,
        String currency,
        Direction direction,
        String transactedAt,
        ZoneId localZone,
        String description,
        String mcc,
        String maskedCardRef) {

    /** {@code numeric(19,4)}: four decimal places, fifteen integer digits. */
    static final int MAX_SCALE = 4;

    static final int MAX_INTEGER_DIGITS = 15;

    /** Longer ids are refused: the unique index on {@code (source, source_txn_id)} must hold them. */
    static final int MAX_ID_LENGTH = 255;

    /** The range of PostgreSQL {@code timestamptz}: 4713 BC to 294276 AD. */
    static final Instant EARLIEST = Instant.parse("-4713-11-24T00:00:00Z");

    static final Instant LATEST = Instant.parse("+294276-12-31T23:59:59.999999Z");

    private static final Pattern DECIMAL = Pattern.compile("^[+-]?(\\d+(\\.\\d*)?|\\.\\d+)$");
    private static final Pattern CURRENCY_CODE = Pattern.compile("^[A-Z]{3}$");
    private static final Pattern EPOCH_MILLIS = Pattern.compile("^\\d{1,15}$");
    private static final Pattern MCC_CODE = Pattern.compile("^\\d{4}$");
    private static final Pattern MASKED_CARD_REF = Pattern.compile("^\\*{4}\\d{4}$");

    /** Checks the record and, when valid, returns it as the canonical transaction of this customer. */
    public Normalisation normalise(Source source, UUID customerId) {
        RejectionReason idProblem = idProblem();
        if (idProblem != null) {
            return reject(idProblem);
        }
        if (amount == null || !DECIMAL.matcher(amount).matches()) {
            return reject(RejectionReason.UNREADABLE_AMOUNT);
        }
        BigDecimal value = new BigDecimal(amount);
        if (value.signum() <= 0) {
            return reject(RejectionReason.NON_POSITIVE_AMOUNT);
        }
        BigDecimal stripped = value.stripTrailingZeros();
        if (stripped.scale() > MAX_SCALE) {
            return reject(RejectionReason.TOO_MANY_DECIMAL_PLACES);
        }
        if (stripped.precision() - stripped.scale() > MAX_INTEGER_DIGITS) {
            return reject(RejectionReason.AMOUNT_TOO_LARGE);
        }
        if (!isKnownCurrency(currency)) {
            return reject(RejectionReason.UNKNOWN_CURRENCY);
        }
        Instant instant = parseInstant();
        if (instant == null) {
            return reject(RejectionReason.UNREADABLE_TIMESTAMP);
        }
        if (direction == null) {
            return reject(RejectionReason.MISSING_DIRECTION);
        }
        RejectionReason textProblem = textProblem();
        if (textProblem != null) {
            return reject(textProblem);
        }
        return new Normalisation.Accepted(new CanonicalTransaction(
                source,
                sourceTxnId,
                customerId,
                value.setScale(MAX_SCALE),
                currency,
                direction,
                instant,
                description,
                mcc,
                maskedCardRef));
    }

    /** Why the source's transaction id is refused, or null when it is usable. */
    private RejectionReason idProblem() {
        if (sourceTxnId == null || sourceTxnId.isBlank()) {
            return RejectionReason.MISSING_TRANSACTION_ID;
        }
        if (sourceTxnId.length() > MAX_ID_LENGTH || sourceTxnId.indexOf('\0') >= 0) {
            return RejectionReason.MALFORMED_TRANSACTION_ID;
        }
        return null;
    }

    /** Why the description, MCC or card reference is refused, or null when all are usable. */
    private RejectionReason textProblem() {
        if (description == null || description.isBlank()) {
            return RejectionReason.MISSING_DESCRIPTION;
        }
        if (description.indexOf('\0') >= 0) {
            return RejectionReason.MALFORMED_DESCRIPTION;
        }
        if (mcc != null && !MCC_CODE.matcher(mcc).matches()) {
            return RejectionReason.MALFORMED_MCC;
        }
        if (maskedCardRef != null && !MASKED_CARD_REF.matcher(maskedCardRef).matches()) {
            return RejectionReason.MALFORMED_MASKED_CARD_REF;
        }
        return null;
    }

    private Normalisation reject(RejectionReason reason) {
        boolean hasId = sourceTxnId != null && !sourceTxnId.isBlank();
        return new Normalisation.Rejected(hasId ? sourceTxnId : null, reason);
    }

    private static boolean isKnownCurrency(String code) {
        if (code == null || !CURRENCY_CODE.matcher(code).matches()) {
            return false;
        }
        try {
            Currency known = Currency.getInstance(code);
            // XXX, XTS and the metal and fund codes (XAU, XDR...) have no minor unit: not money.
            return known.getCurrencyCode().equals(code) && known.getDefaultFractionDigits() >= 0;
        } catch (IllegalArgumentException _) {
            return false;
        }
    }

    /**
     * The transaction instant to the microsecond, as {@code timestamptz} stores it, or null when
     * the text cannot be read unambiguously or lies outside what PostgreSQL can store.
     */
    private Instant parseInstant() {
        Instant instant = readInstant();
        if (instant == null || instant.isBefore(EARLIEST) || instant.isAfter(LATEST)) {
            return null;
        }
        return instant.truncatedTo(ChronoUnit.MICROS);
    }

    private Instant readInstant() {
        if (transactedAt == null || transactedAt.isBlank()) {
            return null;
        }
        if (EPOCH_MILLIS.matcher(transactedAt).matches()) {
            return Instant.ofEpochMilli(Long.parseLong(transactedAt));
        }
        try {
            return OffsetDateTime.parse(transactedAt).toInstant();
        } catch (DateTimeParseException _) {
            // No offset: a local date-time, read in the source's zone.
            if (localZone == null) {
                return null;
            }
            try {
                return LocalDateTime.parse(transactedAt).atZone(localZone).toInstant();
            } catch (DateTimeException _) {
                return null;
            }
        }
    }

    /** Never prints the description or the card reference (NFR5). */
    @Override
    public String toString() {
        return "CanonicalCandidate[sourceTxnId=" + sourceTxnId + "]";
    }
}
