package com.percyvalmasuku.txagg.mocks.eft;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /eft/customers/{customerId}/payments}, as fixed by {@code sources/eft.openapi.yaml}:
 * opaque continuation-token pagination over a customer's records in arrival order. Parameters are
 * read as text and checked here, so every refusal has the description's error body and never
 * repeats the value sent.
 *
 * <p>The token is base64url, without padding, of {@code eft:<n>}, where {@code n} is the number of
 * the customer's records already returned. Clients must treat it as opaque.
 */
@RestController
public class EftController {

    static final int DEFAULT_LIMIT = 25;
    static final int MAX_LIMIT = 100;

    /** The description's {@code maxLength} of {@code after}. */
    private static final int MAX_TOKEN_LENGTH = 256;

    private static final String TOKEN_PREFIX = "eft:";
    private static final Pattern UUID_FORM = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
    private static final Pattern LIMIT_FORM = Pattern.compile("^\\d{1,3}$");
    private static final Pattern TOKEN_TEXT = Pattern.compile("^eft:(0|[1-9]\\d{0,17})$");
    private static final Pattern BASE64URL = Pattern.compile("^[A-Za-z0-9_-]+$");

    private final EftMock eft;

    public EftController(EftMock eft) {
        this.eft = eft;
    }

    /** The {@code EftPaymentBatch} body. */
    public record EftPaymentBatch(List<EftPayment> items, String next) {}

    /** The {@code EftError} body. */
    public record EftError(String errorCode, String errorDescription) {

        static ResponseEntity<Object> invalid(String description) {
            return ResponseEntity.badRequest().body(new EftError("EFT-400", description));
        }
    }

    @GetMapping(path = "/eft/customers/{customerId}/payments", produces = "application/json")
    public ResponseEntity<Object> list(
            @PathVariable String customerId,
            @RequestParam(required = false) String after,
            @RequestParam(required = false) String limit) {
        if (!UUID_FORM.matcher(customerId).matches()) {
            return EftError.invalid("customerId must be a lower-case UUID");
        }
        int batchSize = limit == null ? DEFAULT_LIMIT : limit(limit);
        if (batchSize < 1 || batchSize > MAX_LIMIT) {
            return EftError.invalid("limit must be an integer from 1 to " + MAX_LIMIT);
        }
        long from = after == null ? 0 : position(after);
        if (from < 0) {
            return invalidToken();
        }

        EftPaymentStore.Batch batch;
        try {
            batch = eft.after(UUID.fromString(customerId), from, batchSize);
        } catch (IllegalArgumentException _) {
            // A token of this source, but past this customer's current end.
            return invalidToken();
        }
        return ResponseEntity.ok(new EftPaymentBatch(batch.items(), token(batch.end())));
    }

    /** The token that marks {@code position} records of a customer as returned. */
    static String token(long position) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((TOKEN_PREFIX + position).getBytes(StandardCharsets.US_ASCII));
    }

    /** The position a token marks, or -1 when it is not a token this source issues. */
    static long position(String token) {
        if (token.isEmpty() || token.length() > MAX_TOKEN_LENGTH || !BASE64URL.matcher(token).matches()) {
            return -1;
        }
        String text;
        try {
            text = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.US_ASCII);
        } catch (IllegalArgumentException _) {
            return -1;
        }
        Matcher matcher = TOKEN_TEXT.matcher(text);
        if (!matcher.matches()) {
            return -1;
        }
        long position = Long.parseLong(matcher.group(1));
        // Only the exact form this source issues: no alternative encoding of the same text.
        return token(position).equals(token) ? position : -1;
    }

    private static ResponseEntity<Object> invalidToken() {
        return EftError.invalid("after is not a valid continuation token");
    }

    /** The value as an integer from 0 to 999, or -1 when it is not one. */
    private static int limit(String value) {
        return LIMIT_FORM.matcher(value).matches() ? Integer.parseInt(value) : -1;
    }
}
