package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * One page of the transaction list.
 *
 * @param items newest first, by {@code transactedAt} then {@code id}, both descending
 * @param nextCursor the opaque cursor of the next page; null on the last page
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record TransactionPage(
        List<TransactionView> items,
        @Schema(types = {"string", "null"}, description = "Opaque; pass it as `cursor` for the next page. Null on the last page.")
                String nextCursor) {}
