package com.percyvalmasuku.txagg.mocks.pos;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /pos/merchants/{merchantId}/sales}, as fixed by {@code sources/pos.openapi.yaml}: a
 * bare JSON array of a merchant's sales in arrival order, paged through a {@code Link} header whose
 * {@code rel="next"} URL starts after the last sale returned. Parameters are read as text and
 * checked here, so every refusal has the description's error body and never repeats the value
 * sent.
 */
@RestController
public class PosController {

    static final int DEFAULT_PAGE_LIMIT = 20;
    static final int MAX_PAGE_LIMIT = 100;

    private static final Pattern UUID_FORM = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
    private static final Pattern PAGE_LIMIT_FORM = Pattern.compile("^\\d{1,3}$");

    private final PosMock pos;

    public PosController(PosMock pos) {
        this.pos = pos;
    }

    /** The {@code PosError} body. */
    public record PosError(String error, String message) {

        static ResponseEntity<Object> invalid(String message) {
            return ResponseEntity.badRequest().body(new PosError("invalid_request", message));
        }
    }

    @GetMapping(path = "/pos/merchants/{merchantId}/sales", produces = "application/json")
    public ResponseEntity<Object> list(
            @PathVariable String merchantId,
            @RequestParam(required = false) String startingAfter,
            @RequestParam(required = false) String pageLimit) {
        if (!UUID_FORM.matcher(merchantId).matches()) {
            return PosError.invalid("merchantId must be a lower-case UUID");
        }
        int limit = pageLimit == null ? DEFAULT_PAGE_LIMIT : pageLimit(pageLimit);
        if (limit < 1 || limit > MAX_PAGE_LIMIT) {
            return PosError.invalid("pageLimit must be an integer from 1 to " + MAX_PAGE_LIMIT);
        }
        if (startingAfter != null && startingAfter.isEmpty()) {
            return PosError.invalid("startingAfter must not be empty");
        }

        Optional<PosSaleStore.Page> found = pos.after(UUID.fromString(merchantId), startingAfter, limit);
        if (found.isEmpty()) {
            return PosError.invalid("startingAfter is not a sale of this merchant");
        }
        PosSaleStore.Page page = found.get();
        ResponseEntity.BodyBuilder ok = ResponseEntity.ok();
        if (page.more()) {
            ok.header(HttpHeaders.LINK, next(merchantId, page.sales().getLast().saleId(), limit));
        }
        return ok.body(page.sales());
    }

    /** The {@code Link} value pointing at the page after {@code lastSaleId}. */
    static String next(String merchantId, String lastSaleId, int limit) {
        return "</pos/merchants/" + merchantId + "/sales?startingAfter="
                + URLEncoder.encode(lastSaleId, StandardCharsets.UTF_8) + "&pageLimit=" + limit + ">; rel=\"next\"";
    }

    /** The value as an integer from 0 to 999, or -1 when it is not one. */
    private static int pageLimit(String value) {
        return PAGE_LIMIT_FORM.matcher(value).matches() ? Integer.parseInt(value) : -1;
    }
}
