package com.percyvalmasuku.txagg.ingestion.adapter.in.rest;

import java.util.Optional;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * The customer a request acts for (AD-10): the token's {@code customer_id} claim and nothing else.
 * No request parameter, header or body is ever read for it.
 */
public final class CurrentCustomer {

    public static final String CLAIM = "customer_id";

    private CurrentCustomer() {}

    /**
     * The claim as a UUID, empty when absent or not a canonical lower-case UUID string, the form
     * every id takes in this system (AD-5).
     */
    public static Optional<UUID> from(Jwt jwt) {
        if (jwt == null || !(jwt.getClaims().get(CLAIM) instanceof String value)) {
            return Optional.empty();
        }
        try {
            UUID id = UUID.fromString(value);
            // UUID.toString is canonical and lower-case: an upper-case or abbreviated form differs.
            return id.toString().equals(value) ? Optional.of(id) : Optional.empty();
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }
    }

    /**
     * The customer of an authorised request; the security configuration has refused any token
     * without a valid claim, so its absence here is a bug.
     */
    public static UUID of(Jwt jwt) {
        return from(jwt).orElseThrow(() -> new IllegalStateException("authorised request without " + CLAIM));
    }
}
