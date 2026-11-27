package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.adapter.out.persistence.TaxonomyQuery;
import com.percyvalmasuku.txagg.query.adapter.out.persistence.TransactionListQuery.Filter;
import com.percyvalmasuku.txagg.query.domain.CategorisationStatus;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction.Direction;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction.Source;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.List;
import java.util.StringJoiner;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The filters of {@code GET /transactions} (FR22) as sent: every one optional, all given ones holding
 * together. {@link #filter} parses and validates them into the query's {@link Filter}; a refusal names
 * the parameter, never the value sent. {@link #fingerprint} binds a cursor to the filters it was
 * written under.
 *
 * @param from the earliest business date, inclusive
 * @param to the latest business date, inclusive
 * @param categoryCode a category code of the taxonomy
 * @param groupCode a group code of the taxonomy
 * @param source the source system
 * @param direction money in or out
 * @param status where the transaction stands in categorisation
 * @param minAmount the least amount, inclusive
 * @param maxAmount the greatest amount, inclusive
 * @param q text the description contains, ignoring case (FR23); matched as sent, never logged
 */
public record TransactionFilterParams(
        @Parameter(description = "Earliest business date (Africa/Johannesburg), inclusive.",
                        schema = @Schema(type = "string", format = "date", example = "2026-11-01"))
                String from,
        @Parameter(description = "Latest business date (Africa/Johannesburg), inclusive; not before from.",
                        schema = @Schema(type = "string", format = "date", example = "2026-11-30"))
                String to,
        @Parameter(description = "A category code of GET /categories. A pending transaction has no category, "
                                + "so never matches.",
                        schema = @Schema(type = "string", pattern = CODE_PATTERN, example = "RENT_AND_PREMISES"))
                String categoryCode,
        @Parameter(description = "A group code of GET /categories: transactions categorised in any category "
                                + "of the group.",
                        schema = @Schema(type = "string", pattern = CODE_PATTERN, example = "OPERATING"))
                String groupCode,
        @Parameter(description = "The source system.",
                        schema = @Schema(type = "string", allowableValues = {"CARD", "EFT", "CASH_VOUCHER", "POS"}))
                String source,
        @Parameter(description = "Money in (CREDIT) or out (DEBIT).",
                        schema = @Schema(type = "string", allowableValues = {"CREDIT", "DEBIT"}))
                String direction,
        @Parameter(description = "Where the transaction stands in categorisation.",
                        schema = @Schema(type = "string",
                                allowableValues = {"PENDING", "CATEGORISED", "OVERRIDDEN"}))
                String status,
        @Parameter(description = "Least amount (the magnitude, whatever the direction), inclusive.",
                        schema = @Schema(type = "string", pattern = AMOUNT_PATTERN, example = "100.00"))
                String minAmount,
        @Parameter(description = "Greatest amount (the magnitude, whatever the direction), inclusive; not "
                                + "below minAmount.",
                        schema = @Schema(type = "string", pattern = AMOUNT_PATTERN, example = "2500"))
                String maxAmount,
        @Parameter(description = "Text the description contains, ignoring case; matched as sent, without "
                                + "trimming, and %, _ and \\ in it match themselves. 2 to 100 Unicode code points, "
                                + "without NUL.",
                        schema = @Schema(type = "string", minLength = Q_MIN_LENGTH, maxLength = Q_MAX_LENGTH,
                                example = "woolworths"))
                String q) {

    /** The taxonomy's code format; a code must also be in the taxonomy. */
    static final String CODE_PATTERN = "^[A-Z][A-Z0-9]*(_[A-Z0-9]+)*$";
    /** Non-negative, at most 15 integer and 4 fraction digits: what {@code numeric(19,4)} holds. */
    static final String AMOUNT_PATTERN = "^\\d{1,15}(\\.\\d{1,4})?$";

    /** The fewest characters (code points) of a search. */
    static final int Q_MIN_LENGTH = 2;
    /** The most characters (code points) of a search. */
    static final int Q_MAX_LENGTH = 100;

    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern AMOUNT = Pattern.compile("\\d{1,15}(?:\\.\\d{1,4})?");
    /** The bytes of the SHA-256 of the canonical form kept in a cursor. */
    private static final int FINGERPRINT_BYTES = 8;

    /**
     * The filters, parsed. The taxonomy is read once, and only when a code is given.
     *
     * @throws InvalidParameterException naming the first parameter refused; the taxonomy codes are
     *     checked last
     */
    public Filter filter(TaxonomyQuery taxonomy) {
        LocalDate fromDate = parse("from", from, TransactionFilterParams::date);
        LocalDate toDate = parse("to", to, TransactionFilterParams::date);
        Source sourceValue = parse("source", source, Source::valueOf);
        Direction directionValue = parse("direction", direction, Direction::valueOf);
        CategorisationStatus statusValue = parse("status", status, CategorisationStatus::valueOf);
        BigDecimal min = parse("minAmount", minAmount, TransactionFilterParams::amount);
        BigDecimal max = parse("maxAmount", maxAmount, TransactionFilterParams::amount);
        String search = parse("q", q, TransactionFilterParams::search);
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw new InvalidParameterException("from");
        }
        if (min != null && max != null && min.compareTo(max) > 0) {
            throw new InvalidParameterException("minAmount");
        }
        // Last: the only checks that read the database.
        Supplier<List<TaxonomyQuery.Group>> groups = memoised(taxonomy);
        String category = parse("categoryCode", categoryCode, code -> groups.get().stream()
                .flatMap(group -> group.categories().stream())
                .anyMatch(known -> known.code().equals(code)) ? code : null);
        String group = parse("groupCode", groupCode, code -> groups.get().stream()
                .anyMatch(known -> known.code().equals(code)) ? code : null);
        return new Filter(fromDate, toDate, category, group, sourceValue, directionValue, statusValue, min, max,
                search);
    }

    /**
     * The first 8 bytes, as hex, of the SHA-256 of the canonical form of {@code filter}: each given
     * filter as {@code name=value} in a fixed order, values URL-encoded, amounts without trailing
     * zeros, so equal filters have equal fingerprints however they were written. A filter added later
     * is appended only when given, which leaves every earlier fingerprint as it was.
     */
    public static String fingerprint(Filter filter) {
        StringJoiner canonical = new StringJoiner("&");
        append(canonical, "from", filter.from());
        append(canonical, "to", filter.to());
        append(canonical, "categoryCode", filter.categoryCode());
        append(canonical, "groupCode", filter.groupCode());
        append(canonical, "source", filter.source());
        append(canonical, "direction", filter.direction());
        append(canonical, "status", filter.status());
        append(canonical, "minAmount", normalised(filter.minAmount()));
        append(canonical, "maxAmount", normalised(filter.maxAmount()));
        append(canonical, "q", filter.search());
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, FINGERPRINT_BYTES);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java platform provides SHA-256", e);
        }
    }

    private static void append(StringJoiner canonical, String name, Object value) {
        if (value != null) {
            String text = value instanceof Enum<?> constant ? constant.name() : value.toString();
            canonical.add(name + "=" + URLEncoder.encode(text, StandardCharsets.UTF_8));
        }
    }

    private static String normalised(BigDecimal amount) {
        return amount == null ? null : amount.stripTrailingZeros().toPlainString();
    }

    /**
     * {@code value} parsed by {@code parser}, or null when not sent. An empty value, a parser's
     * refusal or its null are a malformed {@code name}.
     */
    private static <T> T parse(String name, String value, Function<String, T> parser) {
        if (value == null) {
            return null;
        }
        T parsed;
        try {
            parsed = value.isEmpty() ? null : parser.apply(value);
        } catch (IllegalArgumentException | DateTimeParseException _) {
            parsed = null;
        }
        if (parsed == null) {
            throw new InvalidParameterException(name);
        }
        return parsed;
    }

    /** {@code YYYY-MM-DD} only, a real date: ISO's wider forms such as {@code +12026-01-01} are refused. */
    private static LocalDate date(String value) {
        return DATE.matcher(value).matches() ? LocalDate.parse(value) : null;
    }

    /**
     * The text as sent, when it is 2 to 100 code points long and holds no NUL, which PostgreSQL
     * refuses in text; nothing is trimmed.
     */
    private static String search(String value) {
        int length = value.codePointCount(0, value.length());
        return length >= Q_MIN_LENGTH && length <= Q_MAX_LENGTH && value.indexOf('\0') < 0 ? value : null;
    }

    private static BigDecimal amount(String value) {
        return AMOUNT.matcher(value).matches() ? new BigDecimal(value) : null;
    }

    private static Supplier<List<TaxonomyQuery.Group>> memoised(TaxonomyQuery taxonomy) {
        return new Supplier<>() {
            private List<TaxonomyQuery.Group> groups;

            @Override
            public List<TaxonomyQuery.Group> get() {
                if (groups == null) {
                    groups = taxonomy.groups();
                }
                return groups;
            }
        };
    }
}
