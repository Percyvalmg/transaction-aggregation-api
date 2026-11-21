package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.adapter.out.persistence.TaxonomyQuery;
import com.percyvalmasuku.txagg.query.adapter.out.persistence.TransactionListQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.ZoneId;
import java.util.List;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ExtendedServletRequestDataBinder;

/**
 * The customer's own transactions (FR21), optionally filtered (FR22). The customer is the token's
 * {@code customer_id} claim; any customer id in the query is ignored.
 */
@RestController
@Tag(name = "Transactions")
public class TransactionsController {

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 200;

    private final TransactionListQuery query;
    private final TaxonomyQuery taxonomy;
    private final ZoneId businessZone;

    /** @param businessZone the zone whose offset {@code transactedAt} is shown at ({@code txagg.business-zone}) */
    public TransactionsController(TransactionListQuery query, TaxonomyQuery taxonomy, ZoneId businessZone) {
        this.query = query;
        this.taxonomy = taxonomy;
        this.businessZone = businessZone;
    }

    /** Filters come from the query only: Spring would otherwise bind same-named request headers too. */
    @InitBinder
    void queryOnly(WebDataBinder binder) {
        if (binder instanceof ExtendedServletRequestDataBinder servlet) {
            servlet.setHeaderPredicate(name -> false);
        }
    }

    @Operation(
            operationId = "listTransactions",
            summary = "List my transactions",
            description = "Newest first, by transactedAt then id, both descending. Keyset pagination: "
                    + "follow nextCursor until it is null; rows ingested meanwhile neither repeat nor shift. "
                    + "Every filter is optional and all given ones hold together; a cursor is valid only with "
                    + "the filters of the page that wrote it. A refused parameter is an invalid-parameter "
                    + "problem whose parameter member names it.")
    @GetMapping(path = "/transactions", version = "1", produces = MediaType.APPLICATION_JSON_VALUE)
    public TransactionPage list(
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "Most transactions in the page.",
                            schema = @Schema(type = "integer", format = "int32", minimum = "1", maximum = "200",
                                    defaultValue = "50"))
                    @RequestParam(name = "limit", required = false) Integer limit,
            @Parameter(description = "Opaque cursor from the previous page's nextCursor.")
                    @RequestParam(name = "cursor", required = false) String cursor,
            @ParameterObject TransactionFilterParams filters) {
        int size = limit == null ? DEFAULT_LIMIT : limit;
        if (size < 1 || size > MAX_LIMIT) {
            throw new InvalidParameterException("limit");
        }
        TransactionListQuery.Filter filter = filters.filter(taxonomy);
        String fingerprint = TransactionFilterParams.fingerprint(filter);
        TransactionListQuery.After after = null;
        if (cursor != null) {
            PageCursor position = PageCursor.decode(cursor, fingerprint);
            after = new TransactionListQuery.After(position.transactedAt(), position.id());
        }
        TransactionListQuery.Slice slice = query.list(CurrentCustomer.of(jwt), filter, after, size);
        List<TransactionView> items = slice.rows().stream()
                .map(row -> TransactionView.of(row, businessZone))
                .toList();
        String next = null;
        if (slice.more()) {
            var last = slice.rows().getLast().transaction();
            next = new PageCursor(last.transactedAt(), last.transactionId(), fingerprint).encode();
        }
        return new TransactionPage(items, next);
    }
}
