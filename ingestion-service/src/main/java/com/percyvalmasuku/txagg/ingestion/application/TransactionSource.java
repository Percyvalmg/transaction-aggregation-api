package com.percyvalmasuku.txagg.ingestion.application;

import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.util.Optional;
import java.util.UUID;

/**
 * The one port to a transaction source (AD-12), designed against the four pagination schemes of
 * the source descriptions in {@code contracts}. The cursor is an opaque string that only the
 * adapter reads: it says where in the source's arrival order the next page starts.
 *
 * <p>How each scheme maps onto the cursor:
 * <ul>
 *   <li>{@code CARD} (page number): {@code <page>:<position>}. The adapter fetches {@code page}
 *       and drops its first {@code position} records; the next cursor is {@code <page+1>:0} when
 *       the page was full, else {@code <page>:<count>}. Append-only arrival order keeps page
 *       numbers stable.
 *   <li>{@code EFT} (opaque token): the {@code next} token verbatim; absent means no {@code after}.
 *   <li>{@code CASH_VOUCHER} (sequence): {@code lastSeq} as decimal text; absent means
 *       {@code sinceSeq=0}.
 *   <li>{@code POS} ({@code Link} header): the last {@code saleId} read; absent means no
 *       {@code startingAfter}. No {@code rel="next"} only means the next fetch may be empty.
 * </ul>
 */
public interface TransactionSource {

    /** The source this adapter reads. */
    Source source();

    /**
     * Fetches the page that follows {@code cursor} in arrival order.
     *
     * @param cursor where the previous page ended; empty for the first fetch ever
     * @return the records after the cursor; no candidates means the customer is caught up
     */
    SourcePage fetchPage(UUID customerId, Optional<String> cursor);
}
