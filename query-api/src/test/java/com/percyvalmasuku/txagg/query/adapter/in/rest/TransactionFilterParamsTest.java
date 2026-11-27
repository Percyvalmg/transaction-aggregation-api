package com.percyvalmasuku.txagg.query.adapter.in.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.query.adapter.out.persistence.TaxonomyQuery;
import com.percyvalmasuku.txagg.query.adapter.out.persistence.TransactionListQuery.Filter;
import com.percyvalmasuku.txagg.query.domain.CategorisationStatus;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction.Direction;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction.Source;
import io.swagger.v3.oas.annotations.Parameter;
import java.lang.reflect.Constructor;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class TransactionFilterParamsTest {

    private final CountingTaxonomy taxonomy = new CountingTaxonomy();

    @Test
    void noFilterIsTheWholeListAndReadsNoTaxonomy() {
        assertThat(params(Map.of()).filter(taxonomy))
                .isEqualTo(new Filter(null, null, null, null, null, null, null, null, null, null));
        assertThat(taxonomy.reads).isZero();
    }

    @Test
    void parsesEveryFilter() {
        Filter filter = params(Map.of("from", "2026-11-01", "to", "2026-11-30", "categoryCode", "RENT_AND_PREMISES",
                        "groupCode", "OPERATING", "source", "CASH_VOUCHER", "direction", "DEBIT", "status", "OVERRIDDEN",
                        "minAmount", "0.5", "maxAmount", "999999999999999.9999", "q", "Woolworths"))
                .filter(taxonomy);

        assertThat(filter).isEqualTo(new Filter(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30),
                "RENT_AND_PREMISES", "OPERATING", Source.CASH_VOUCHER, Direction.DEBIT, CategorisationStatus.OVERRIDDEN,
                new BigDecimal("0.5"), new BigDecimal("999999999999999.9999"), "Woolworths"));
        assertThat(taxonomy.reads).as("the taxonomy is read once for both codes").isEqualTo(1);
    }

    @Test
    void equalBoundsAndAGroupWithACategoryOfAnotherGroupAreAccepted() {
        Filter filter = params(Map.of("from", "2026-11-10", "to", "2026-11-10", "minAmount", "100",
                        "maxAmount", "100.0000", "groupCode", "OPERATING", "categoryCode", "SALES_REVENUE"))
                .filter(taxonomy);

        assertThat(filter.from()).isEqualTo(filter.to());
        assertThat(filter.minAmount()).isEqualByComparingTo(filter.maxAmount());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "source        | card",
        "source        | FAX",
        "source        | ' EFT'",
        "direction     | debit",
        "status        | UNCATEGORISED",
        "categoryCode  | NOPE",
        "categoryCode  | OPERATING",
        "categoryCode  | rent_and_premises",
        "groupCode     | NOPE",
        "groupCode     | RENT_AND_PREMISES",
        "from          | 2026-13-01",
        "from          | 2026-02-30",
        "from          | 2026-1-01",
        "from          | +12026-01-01",
        "from          | 2026-11-10T00:00:00Z",
        "to            | yesterday",
        "minAmount     | -1",
        "minAmount     | 1e3",
        "minAmount     | 1.",
        "minAmount     | .5",
        "minAmount     | 1.23456",
        "minAmount     | 1000000000000000",
        "maxAmount     | +5",
        "maxAmount     | 1,000"
    })
    void refusesAMalformedOrUnknownValueNamingTheParameter(String name, String value) {
        assertRefused(Map.of(name, value), name);
    }

    @ParameterizedTest
    @ValueSource(strings = {"from", "to", "categoryCode", "groupCode", "source", "direction", "status", "minAmount",
        "maxAmount", "q"})
    void anEmptyValueIsMalformed(String name) {
        assertRefused(Map.of(name, ""), name);
    }

    // --- Search ---------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"ab", "  ", " a", "50%", "f_1", "a\\b", "\u00e9\u00e8", "\uD83D\uDE00\uD83D\uDE00"})
    void aSearchOfTwoOrMoreCodePointsIsKeptAsSent(String text) {
        assertThat(params(Map.of("q", text)).filter(taxonomy).search()).isEqualTo(text);
        assertThat(taxonomy.reads).isZero();
    }

    @Test
    void aSearchOfAHundredCodePointsIsAcceptedEvenWhenItIsTwoHundredChars() {
        String ascii = "a".repeat(100);
        String emoji = "\uD83D\uDE00".repeat(100);

        assertThat(params(Map.of("q", ascii)).filter(taxonomy).search()).isEqualTo(ascii);
        assertThat(params(Map.of("q", emoji)).filter(taxonomy).search()).isEqualTo(emoji);
    }

    @Test
    void aSearchOutsideTwoToAHundredCodePointsIsRefused() {
        assertRefused(Map.of("q", "a"), "q");
        assertRefused(Map.of("q", "\uD83D\uDE00"), "q");
        assertRefused(Map.of("q", "a".repeat(101)), "q");
        assertRefused(Map.of("q", "\uD83D\uDE00".repeat(101)), "q");
    }

    @Test
    void aSearchHoldingANulIsRefused() {
        assertRefused(Map.of("q", "a\u0000b"), "q");
        assertRefused(Map.of("q", "\u0000\u0000"), "q");
    }

    @Test
    void theDocumentedSearchBoundsAreTheChecked() throws Exception {
        var schema = TransactionFilterParams.class.getDeclaredField("q").getAnnotation(Parameter.class).schema();

        assertThat(schema.minLength()).isEqualTo(2);
        assertThat(schema.maxLength()).isEqualTo(100);
    }

    @Test
    void fromAfterToNamesFrom() {
        assertRefused(Map.of("from", "2026-11-11", "to", "2026-11-10"), "from");
    }

    @Test
    void minAboveMaxNamesMinAmount() {
        assertRefused(Map.of("minAmount", "100.01", "maxAmount", "100"), "minAmount");
    }

    @Test
    void theRefusalNeverCarriesTheValue() {
        assertThatThrownBy(() -> params(Map.of("source", "s3cr3t")).filter(taxonomy))
                .hasMessage("invalid query parameter: source")
                .hasMessageNotContaining("s3cr3t");
    }

    // --- Fingerprint ---------------------------------------------------------------------------

    @Test
    void theFingerprintIsSixteenHexDigitsAndStable() {
        String none = TransactionFilterParams.fingerprint(Filter.NONE);

        // SHA-256 of the empty canonical form: e3b0c442 98fc1c14 ...
        assertThat(none).matches("[0-9a-f]{16}").isEqualTo("e3b0c44298fc1c14");
        assertThat(fingerprint(Map.of("source", "EFT"))).isEqualTo(fingerprint(Map.of("source", "EFT")));
    }

    @Test
    void aFingerprintWithoutASearchIsWhatItWasBeforeSearchExisted() {
        // The canonical form without q is unchanged: SHA-256("source=EFT") and SHA-256("") as before.
        assertThat(fingerprint(Map.of())).isEqualTo("e3b0c44298fc1c14");
        assertThat(fingerprint(Map.of("source", "EFT"))).isEqualTo(sha256Prefix("source=EFT"));
        assertThat(fingerprint(Map.of("source", "EFT", "q", "ab"))).isEqualTo(sha256Prefix("source=EFT&q=ab"));
    }

    private static String sha256Prefix(String canonical) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void equalAmountsWrittenDifferentlyHaveOneFingerprint() {
        assertThat(fingerprint(Map.of("minAmount", "100", "maxAmount", "250.5")))
                .isEqualTo(fingerprint(Map.of("minAmount", "100.0000", "maxAmount", "250.50")));
        assertThat(fingerprint(Map.of("minAmount", "0"))).isEqualTo(fingerprint(Map.of("minAmount", "0.00")));
    }

    @Test
    void differentFiltersHaveDifferentFingerprints() {
        List<String> fingerprints = List.of(
                fingerprint(Map.of()),
                fingerprint(Map.of("source", "EFT")),
                fingerprint(Map.of("source", "CARD")),
                fingerprint(Map.of("from", "2026-11-10")),
                fingerprint(Map.of("to", "2026-11-10")),
                fingerprint(Map.of("minAmount", "100")),
                fingerprint(Map.of("maxAmount", "100")),
                fingerprint(Map.of("categoryCode", "UTILITIES")),
                fingerprint(Map.of("groupCode", "UNCATEGORISED")),
                fingerprint(Map.of("categoryCode", "UNCATEGORISED")),
                fingerprint(Map.of("source", "EFT", "direction", "DEBIT")),
                fingerprint(Map.of("status", "PENDING")),
                fingerprint(Map.of("q", "ab")),
                fingerprint(Map.of("q", "AB")),
                fingerprint(Map.of("q", "ab ")),
                fingerprint(Map.of("q", "cd")),
                fingerprint(Map.of("q", "EFT")),
                fingerprint(Map.of("q", "EFT", "source", "EFT")));

        assertThat(fingerprints).doesNotHaveDuplicates();
    }

    @Test
    void everyComponentOfTheFilterIsPartOfTheFingerprint() throws Exception {
        String none = TransactionFilterParams.fingerprint(Filter.NONE);
        RecordComponent[] components = Filter.class.getRecordComponents();
        Class<?>[] types = Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new);
        Constructor<Filter> constructor = Filter.class.getDeclaredConstructor(types);

        for (int i = 0; i < components.length; i++) {
            Object[] values = new Object[components.length];
            values[i] = sample(components[i].getType());
            Filter one = constructor.newInstance(values);

            assertThat(TransactionFilterParams.fingerprint(one))
                    .as(components[i].getName() + " is in the fingerprint")
                    .isNotEqualTo(none);
        }
    }

    private static Object sample(Class<?> type) {
        if (type.isEnum()) {
            return type.getEnumConstants()[0];
        }
        if (type == LocalDate.class) {
            return LocalDate.of(2026, 11, 10);
        }
        if (type == BigDecimal.class) {
            return BigDecimal.ONE;
        }
        if (type == String.class) {
            return "UTILITIES";
        }
        throw new AssertionError("no sample for " + type + ": extend sample() and the fingerprint");
    }

    @Test
    void theTaxonomyIsNotReadWhenAnotherParameterIsRefused() {
        assertRefused(Map.of("categoryCode", "UTILITIES", "source", "card"), "source");
        assertRefused(Map.of("groupCode", "OPERATING", "from", "2026-11-11", "to", "2026-11-10"), "from");

        assertThat(taxonomy.reads).isZero();
    }

    // --- Description ---------------------------------------------------------------------------

    @Test
    void theDocumentedValuesAreTheDomainsAndThePatternsAreTheParsers() throws Exception {
        assertThat(allowable("source")).containsExactly(names(Source.values()));
        assertThat(allowable("direction")).containsExactly(names(Direction.values()));
        assertThat(allowable("status")).containsExactly(names(CategorisationStatus.values()));
        Pattern amount = Pattern.compile(TransactionFilterParams.AMOUNT_PATTERN);
        assertThat(amount.matcher("123456789012345.1234").matches()).isTrue();
        assertThat(amount.matcher("-1").matches()).isFalse();
        assertThat(Pattern.compile(TransactionFilterParams.CODE_PATTERN).matcher("RENT_AND_PREMISES").matches())
                .isTrue();
    }

    private static String[] allowable(String component) throws Exception {
        return TransactionFilterParams.class.getDeclaredField(component).getAnnotation(Parameter.class).schema()
                .allowableValues();
    }

    private static String[] names(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).toArray(String[]::new);
    }

    // --- Helpers -------------------------------------------------------------------------------

    private void assertRefused(Map<String, String> values, String parameter) {
        TransactionFilterParams params = params(values);
        assertThatThrownBy(() -> params.filter(taxonomy))
                .isInstanceOf(InvalidParameterException.class)
                .extracting(ex -> ((InvalidParameterException) ex).parameter())
                .isEqualTo(parameter);
    }

    private String fingerprint(Map<String, String> values) {
        return TransactionFilterParams.fingerprint(params(values).filter(taxonomy));
    }

    private static TransactionFilterParams params(Map<String, String> values) {
        Map<String, String> all = new HashMap<>(values);
        return new TransactionFilterParams(all.get("from"), all.get("to"), all.get("categoryCode"),
                all.get("groupCode"), all.get("source"), all.get("direction"), all.get("status"),
                all.get("minAmount"), all.get("maxAmount"), all.get("q"));
    }

    /** A slice of the taxonomy, counting its reads. */
    private static final class CountingTaxonomy extends TaxonomyQuery {

        private int reads;

        CountingTaxonomy() {
            super(null);
        }

        @Override
        public List<Group> groups() {
            reads++;
            return List.of(
                    new Group("INCOME", "Income", List.of(new Category("SALES_REVENUE", "Sales revenue", false))),
                    new Group("OPERATING", "Operating", List.of(
                            new Category("RENT_AND_PREMISES", "Rent & premises", false),
                            new Category("UTILITIES", "Utilities", false))),
                    new Group("UNCATEGORISED", "Uncategorised",
                            List.of(new Category("UNCATEGORISED", "Uncategorised", false))));
        }
    }
}
