package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;

/**
 * The opaque {@code cursor} of the transaction list: the position of the last row of a page, its
 * {@code transactedAt} to the microsecond and its id, as base64url. It only positions the query,
 * which is always filtered by the token's customer, so a cursor of another customer reveals nothing.
 *
 * @param transactedAt the instant of the last row returned
 * @param id the id of the last row returned
 */
public record PageCursor(Instant transactedAt, UUID id) {

    /** Far above any cursor this service writes; a longer value is refused before decoding. */
    private static final int MAX_LENGTH = 128;
    private static final String SEPARATOR = "|";

    public PageCursor {
        Objects.requireNonNull(transactedAt, "transactedAt");
        Objects.requireNonNull(id, "id");
    }

    public String encode() {
        String plain = transactedAt + SEPARATOR + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
    }

    /** @throws InvalidParameterException when {@code cursor} is not one this service wrote */
    public static PageCursor decode(String cursor) {
        if (cursor == null || cursor.isEmpty() || cursor.length() > MAX_LENGTH) {
            throw invalid();
        }
        try {
            String plain = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            int separator = plain.indexOf(SEPARATOR);
            if (separator < 0) {
                throw invalid();
            }
            Instant transactedAt = Instant.parse(plain.substring(0, separator));
            // Outside what the read model can hold, no row is there and the database would refuse it.
            if (transactedAt.isBefore(ReadTransaction.EARLIEST) || transactedAt.isAfter(ReadTransaction.LATEST)) {
                throw invalid();
            }
            String idText = plain.substring(separator + 1);
            UUID id = UUID.fromString(idText);
            // UUID.fromString accepts short forms such as 1-1-1-1-1; only the canonical one is written.
            if (!id.toString().equals(idText)) {
                throw invalid();
            }
            return new PageCursor(transactedAt, id);
        } catch (IllegalArgumentException | DateTimeParseException _) {
            throw invalid();
        }
    }

    private static InvalidParameterException invalid() {
        return new InvalidParameterException("cursor");
    }
}
