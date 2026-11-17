package com.percyvalmasuku.txagg.ingestion.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class CanonicalCandidateTest {

    private static final UUID CUSTOMER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final ZoneId SOUTH_AFRICA = ZoneId.of("Africa/Johannesburg");

    private static CanonicalCandidate valid() {
        return new CanonicalCandidate(
                "C-1", "12.50", "ZAR", Direction.DEBIT, "2026-11-16T08:30:00Z", null,
                "Synthetic purchase", "5411", "****1234");
    }

    private static CanonicalTransaction accepted(CanonicalCandidate candidate) {
        Normalisation result = candidate.normalise(Source.CARD, CUSTOMER);
        assertThat(result).isInstanceOf(Normalisation.Accepted.class);
        return ((Normalisation.Accepted) result).transaction();
    }

    private static Normalisation.Rejected rejected(CanonicalCandidate candidate) {
        Normalisation result = candidate.normalise(Source.CARD, CUSTOMER);
        assertThat(result).isInstanceOf(Normalisation.Rejected.class);
        return (Normalisation.Rejected) result;
    }

    @Test
    void validRecordBecomesTheCanonicalTransaction() {
        CanonicalTransaction transaction = accepted(valid());

        assertThat(transaction.source()).isEqualTo(Source.CARD);
        assertThat(transaction.sourceTxnId()).isEqualTo("C-1");
        assertThat(transaction.customerId()).isEqualTo(CUSTOMER);
        assertThat(transaction.amount()).isEqualTo(new BigDecimal("12.5000"));
        assertThat(transaction.currency()).isEqualTo("ZAR");
        assertThat(transaction.direction()).isEqualTo(Direction.DEBIT);
        assertThat(transaction.transactedAt()).isEqualTo(Instant.parse("2026-11-16T08:30:00Z"));
        assertThat(transaction.description()).isEqualTo("Synthetic purchase");
        assertThat(transaction.mcc()).isEqualTo("5411");
        assertThat(transaction.maskedCardRef()).isEqualTo("****1234");
    }

    @Test
    void mccKeepsItsLeadingZero() {
        CanonicalCandidate candidate = new CanonicalCandidate(
                "C-1", "1", "ZAR", Direction.DEBIT, "2026-11-16T08:30:00Z", null, "Vet", "0742", null);

        assertThat(accepted(candidate).mcc()).isEqualTo("0742");
    }

    @Test
    void mccAndCardReferenceMayBeAbsent() {
        CanonicalCandidate candidate = new CanonicalCandidate(
                "E-1", "1", "ZAR", Direction.CREDIT, "2026-11-16T08:30:00Z", null, "Payroll", null, null);

        CanonicalTransaction transaction = accepted(candidate);
        assertThat(transaction.mcc()).isNull();
        assertThat(transaction.maskedCardRef()).isNull();
    }

    @ParameterizedTest
    @CsvSource({
        "1,          1.0000",
        "0.0001,     0.0001",
        "12.3456,    12.3456",
        "12.34560,   12.3456",
        "100.000000, 100.0000",
        "999999999999999.9999, 999999999999999.9999"
    })
    void amountKeepsUpToFourDecimalPlaces(String amount, String expected) {
        CanonicalCandidate candidate = withAmount(amount);

        BigDecimal stored = accepted(candidate).amount();
        assertThat(stored).isEqualTo(new BigDecimal(expected));
        assertThat(stored.scale()).isEqualTo(4);
    }

    @ParameterizedTest
    @CsvSource({
        "2026-11-16T08:30:00Z,         ,                    2026-11-16T08:30:00Z",
        "2026-11-16T10:30:00+02:00,    ,                    2026-11-16T08:30:00Z",
        "2026-11-16T10:30:00.250+02:00,,                    2026-11-16T08:30:00.250Z",
        "2026-11-16T10:30:00,          Africa/Johannesburg, 2026-11-16T08:30:00Z",
        "2026-11-17T01:00:00,          Africa/Johannesburg, 2026-11-16T23:00:00Z",
        "1794817800000,                ,                    2026-11-16T08:30:00Z"
    })
    void timestampsBecomeUtc(String text, String zone, String utc) {
        CanonicalCandidate candidate = new CanonicalCandidate(
                "C-1", "1", "ZAR", Direction.DEBIT, text, zone == null ? null : ZoneId.of(zone), "x", null, null);

        assertThat(accepted(candidate).transactedAt()).isEqualTo(Instant.parse(utc));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    void missingIdIsRejected(String id) {
        CanonicalCandidate candidate = new CanonicalCandidate(
                id, "1", "ZAR", Direction.DEBIT, "2026-11-16T08:30:00Z", null, "x", null, null);

        Normalisation.Rejected rejection = rejected(candidate);
        assertThat(rejection.reason()).isEqualTo(RejectionReason.MISSING_TRANSACTION_ID);
        assertThat(rejection.sourceTxnId()).isNull();
    }

    @ParameterizedTest
    @CsvSource({
        "0,            NON_POSITIVE_AMOUNT",
        "0.0000,       NON_POSITIVE_AMOUNT",
        "-5.00,        NON_POSITIVE_AMOUNT",
        "1.00001,      TOO_MANY_DECIMAL_PLACES",
        "0.00001,      TOO_MANY_DECIMAL_PLACES",
        "1000000000000000, AMOUNT_TOO_LARGE",
        "abc,          UNREADABLE_AMOUNT",
        "1e3,          UNREADABLE_AMOUNT",
        "'1,50',       UNREADABLE_AMOUNT",
        "'',           UNREADABLE_AMOUNT"
    })
    void badAmountIsRejected(String amount, RejectionReason reason) {
        Normalisation.Rejected rejection = rejected(withAmount(amount));

        assertThat(rejection.reason()).isEqualTo(reason);
        assertThat(rejection.sourceTxnId()).isEqualTo("C-1");
    }

    @Test
    void missingAmountIsRejected() {
        assertThat(rejected(withAmount(null)).reason()).isEqualTo(RejectionReason.UNREADABLE_AMOUNT);
    }

    @ParameterizedTest
    @NullAndEmptySource
    // XXX, XTS, XAU and XDR are ISO 4217 codes, but not currencies an amount can be paid in.
    @ValueSource(strings = {"ZZZ", "zar", "ZA", "RAND", "Z1R", "XXX", "XTS", "XAU", "XDR"})
    void unknownCurrencyIsRejected(String currency) {
        CanonicalCandidate candidate = new CanonicalCandidate(
                "C-1", "1", currency, Direction.DEBIT, "2026-11-16T08:30:00Z", null, "x", null, null);

        assertThat(rejected(candidate).reason()).isEqualTo(RejectionReason.UNKNOWN_CURRENCY);
    }

    @ParameterizedTest
    @CsvSource({
        "'',                   ",
        "yesterday,            ",
        "2026-11-16 08:30:00Z, ",
        "2026-13-01T00:00:00Z, ",
        "2026-11-16T10:30:00,  ",
        "16/11/2026,           Africa/Johannesburg",
        "-1,                   "
    })
    void unreadableTimestampIsRejected(String text, String zone) {
        CanonicalCandidate candidate = new CanonicalCandidate(
                "C-1", "1", "ZAR", Direction.DEBIT, text, zone == null ? null : ZoneId.of(zone), "x", null, null);

        assertThat(rejected(candidate).reason()).isEqualTo(RejectionReason.UNREADABLE_TIMESTAMP);
    }

    @Test
    void missingTimestampIsRejected() {
        CanonicalCandidate candidate = new CanonicalCandidate(
                "C-1", "1", "ZAR", Direction.DEBIT, null, SOUTH_AFRICA, "x", null, null);

        assertThat(rejected(candidate).reason()).isEqualTo(RejectionReason.UNREADABLE_TIMESTAMP);
    }

    @Test
    void missingDirectionIsRejected() {
        CanonicalCandidate candidate = new CanonicalCandidate(
                "C-1", "1", "ZAR", null, "2026-11-16T08:30:00Z", null, "x", null, null);

        assertThat(rejected(candidate).reason()).isEqualTo(RejectionReason.MISSING_DIRECTION);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" "})
    void missingDescriptionIsRejected(String description) {
        CanonicalCandidate candidate = new CanonicalCandidate(
                "C-1", "1", "ZAR", Direction.DEBIT, "2026-11-16T08:30:00Z", null, description, null, null);

        assertThat(rejected(candidate).reason()).isEqualTo(RejectionReason.MISSING_DESCRIPTION);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "742", "07420", "07a2", " 742"})
    void malformedMccIsRejected(String mcc) {
        CanonicalCandidate candidate = new CanonicalCandidate(
                "C-1", "1", "ZAR", Direction.DEBIT, "2026-11-16T08:30:00Z", null, "x", mcc, null);

        assertThat(rejected(candidate).reason()).isEqualTo(RejectionReason.MALFORMED_MCC);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "4111111111111111", "XXXX-XXXX-XXXX-4821", "***1234", "****12345", "****abcd"})
    void malformedCardReferenceIsRejected(String reference) {
        CanonicalCandidate candidate = new CanonicalCandidate(
                "C-1", "1", "ZAR", Direction.DEBIT, "2026-11-16T08:30:00Z", null, "x", null, reference);

        assertThat(rejected(candidate).reason()).isEqualTo(RejectionReason.MALFORMED_MASKED_CARD_REF);
    }

    @Test
    void idWithNulIsRejected() {
        Normalisation.Rejected rejection = rejected(new CanonicalCandidate(
                "C-\u00001", "1", "ZAR", Direction.DEBIT, "2026-11-16T08:30:00Z", null, "x", null, null));

        assertThat(rejection.reason()).isEqualTo(RejectionReason.MALFORMED_TRANSACTION_ID);
    }

    @Test
    void idLongerThan255CharactersIsRejected() {
        String longest = "C".repeat(255);
        CanonicalCandidate fits = new CanonicalCandidate(
                longest, "1", "ZAR", Direction.DEBIT, "2026-11-16T08:30:00Z", null, "x", null, null);
        CanonicalCandidate tooLong = new CanonicalCandidate(
                longest + "C", "1", "ZAR", Direction.DEBIT, "2026-11-16T08:30:00Z", null, "x", null, null);

        assertThat(accepted(fits).sourceTxnId()).hasSize(255);
        assertThat(rejected(tooLong).reason()).isEqualTo(RejectionReason.MALFORMED_TRANSACTION_ID);
    }

    @Test
    void descriptionWithNulIsRejected() {
        CanonicalCandidate candidate = new CanonicalCandidate(
                "C-1", "1", "ZAR", Direction.DEBIT, "2026-11-16T08:30:00Z", null, "Shop\u0000", null, null);

        assertThat(rejected(candidate).reason()).isEqualTo(RejectionReason.MALFORMED_DESCRIPTION);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\u00001234", "*\u0000**1234"})
    void mccOrCardReferenceWithNulIsRejected(String value) {
        CanonicalCandidate withMcc = new CanonicalCandidate(
                "C-1", "1", "ZAR", Direction.DEBIT, "2026-11-16T08:30:00Z", null, "x", value, null);
        CanonicalCandidate withRef = new CanonicalCandidate(
                "C-1", "1", "ZAR", Direction.DEBIT, "2026-11-16T08:30:00Z", null, "x", null, value);

        assertThat(rejected(withMcc).reason()).isEqualTo(RejectionReason.MALFORMED_MCC);
        assertThat(rejected(withRef).reason()).isEqualTo(RejectionReason.MALFORMED_MASKED_CARD_REF);
    }

    @ParameterizedTest
    @ValueSource(strings = {"+294277-01-01T00:00:00Z", "-4714-01-01T00:00:00Z", "+999999999-12-31T23:59:59Z"})
    void instantOutsideTheTimestamptzRangeIsRejected(String text) {
        CanonicalCandidate candidate = new CanonicalCandidate(
                "C-1", "1", "ZAR", Direction.DEBIT, text, null, "x", null, null);

        assertThat(rejected(candidate).reason()).isEqualTo(RejectionReason.UNREADABLE_TIMESTAMP);
    }

    @Test
    void instantIsKeptToTheMicrosecondAsPostgresqlStoresIt() {
        CanonicalCandidate candidate = new CanonicalCandidate(
                "C-1", "1", "ZAR", Direction.DEBIT, "2026-11-16T08:30:00.123456789Z", null, "x", null, null);

        assertThat(accepted(candidate).transactedAt()).isEqualTo(Instant.parse("2026-11-16T08:30:00.123456Z"));
    }

    @Test
    void toStringShowsNeitherDescriptionNorCardReference() {
        CanonicalCandidate candidate = valid();

        assertThat(candidate.toString()).doesNotContain("Synthetic purchase", "****1234");
        assertThat(accepted(candidate).toString()).doesNotContain("Synthetic purchase", "****1234");
    }

    private static CanonicalCandidate withAmount(String amount) {
        return new CanonicalCandidate(
                "C-1", amount, "ZAR", Direction.DEBIT, "2026-11-16T08:30:00Z", null, "x", null, null);
    }
}
