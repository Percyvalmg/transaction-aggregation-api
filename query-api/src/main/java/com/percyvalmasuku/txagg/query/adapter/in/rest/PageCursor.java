package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The opaque {@code cursor} of the transaction list: the position of the last row of a page, its
 * {@code transactedAt} to the microsecond and its id, and the fingerprint of the filters the page was
 * listed under, as base64url. It only positions the query, which is always filtered by the token's
 * customer, so a cursor of another customer reveals nothing; sent with other filters, it is refused.
 *
 * @param transactedAt the instant of the last row returned
 * @param id the id of the last row returned
 * @param filters the {@link TransactionFilterParams#fingerprint fingerprint} of the page's filters
 */
public record PageCursor(Instant transactedAt, UUID id, String filters) {

    /** Far above any cursor this service writes; a longer value is refused before decoding. */
    private static final int MAX_LENGTH = 128;
    private static final String SEPARATOR = "|";
    private static final Pattern SPLIT = Pattern.compile(Pattern.quote(SEPARATOR));
    private static final Pattern FINGERPRINT = Pattern.compile("[0-9a-f]{16}");

    public PageCursor {
        Objects.requireNonNull(transactedAt, "transactedAt");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(filters, "filters");
        if (!FINGERPRINT.matcher(filters).matches()) {
            throw new IllegalArgumentException("filters must be 16 lower-case hex digits");
        }
    }

    public String encode() {
        String plain = transactedAt + SEPARATOR + id + SEPARATOR + filters;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * @param expectedFilters the fingerprint of the filters of the request the cursor came with
     * @throws InvalidParameterException when {@code cursor} is not one this service wrote, or was
     *     written under other filters
     */
    public static PageCursor decode(String cursor, String expectedFilters) {
        if (cursor == null || cursor.isEmpty() || cursor.length() > MAX_LENGTH) {
            throw invalid();
        }
        try {
            String plain = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            String[] parts = SPLIT.split(plain, -1);
            if (parts.length != 3) {
                throw invalid();
            }
            Instant transactedAt = Instant.parse(parts[0]);
            // Outside what the read model can hold, no row is there and the database would refuse it.
            if (transactedAt.isBefore(ReadTransaction.EARLIEST) || transactedAt.isAfter(ReadTransaction.LATEST)) {
                throw invalid();
            }
            UUID id = UUID.fromString(parts[1]);
            // UUID.fromString accepts short forms such as 1-1-1-1-1; only the canonical one is written.
            if (!id.toString().equals(parts[1])) {
                throw invalid();
            }
            // Written under other filters: its position means nothing in this list.
            if (!parts[2].equals(expectedFilters)) {
                throw invalid();
            }
            return new PageCursor(transactedAt, id, parts[2]);
        } catch (IllegalArgumentException | DateTimeParseException _) {
            throw invalid();
        }
    }

    private static InvalidParameterException invalid() {
        return new InvalidParameterException("cursor");
    }
}
