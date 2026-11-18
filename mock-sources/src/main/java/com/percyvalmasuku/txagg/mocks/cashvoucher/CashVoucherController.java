package com.percyvalmasuku.txagg.mocks.cashvoucher;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /cash-vouchers/events}, as fixed by {@code sources/cash-voucher.openapi.yaml}: an
 * account's events read forward from a source-wide sequence number. Parameters are read as text
 * and checked here, so every refusal has the description's error body and never repeats the value
 * sent.
 */
@RestController
public class CashVoucherController {

    static final int DEFAULT_MAX = 100;
    static final int MAX_MAX = 500;

    private static final Pattern UUID_FORM = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
    private static final Pattern MAX_FORM = Pattern.compile("^\\d{1,3}$");
    /** At most 19 digits; the range up to {@code Long.MAX_VALUE} is checked on parsing. */
    private static final Pattern SEQ_FORM = Pattern.compile("^\\d{1,19}$");

    private final CashVoucherMock vouchers;

    public CashVoucherController(CashVoucherMock vouchers) {
        this.vouchers = vouchers;
    }

    /** The {@code CashVoucherEvents} body. */
    public record CashVoucherEvents(List<CashVoucherEvent> events, long lastSeq) {}

    /** The {@code CashVoucherError} body. */
    public record CashVoucherError(int status, String detail) {

        static ResponseEntity<Object> invalid(String detail) {
            return ResponseEntity.badRequest().body(new CashVoucherError(400, detail));
        }
    }

    @GetMapping(path = "/cash-vouchers/events", produces = "application/json")
    public ResponseEntity<Object> list(
            @RequestParam(required = false) String accountRef,
            @RequestParam(required = false) String sinceSeq,
            @RequestParam(required = false) String max) {
        if (accountRef == null || !UUID_FORM.matcher(accountRef).matches()) {
            return CashVoucherError.invalid("accountRef must be a lower-case UUID");
        }
        long since = sinceSeq == null ? -1 : seq(sinceSeq);
        if (since < 0) {
            return CashVoucherError.invalid("sinceSeq must be an integer of 0 or more");
        }
        int batchSize = max == null ? DEFAULT_MAX : max(max);
        if (batchSize < 1 || batchSize > MAX_MAX) {
            return CashVoucherError.invalid("max must be an integer from 1 to " + MAX_MAX);
        }

        CashVoucherEventStore.Batch batch = vouchers.after(UUID.fromString(accountRef), since, batchSize);
        return ResponseEntity.ok(new CashVoucherEvents(batch.events(), batch.lastSeq()));
    }

    /** The value as an integer from 0 to {@code Long.MAX_VALUE}, or -1 when it is not one. */
    static long seq(String value) {
        if (!SEQ_FORM.matcher(value).matches()) {
            return -1;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException _) {
            return -1;
        }
    }

    /** The value as an integer from 0 to 999, or -1 when it is not one. */
    private static int max(String value) {
        return MAX_FORM.matcher(value).matches() ? Integer.parseInt(value) : -1;
    }
}
