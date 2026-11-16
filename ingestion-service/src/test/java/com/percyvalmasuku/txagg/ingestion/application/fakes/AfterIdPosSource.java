package com.percyvalmasuku.txagg.ingestion.application.fakes;

import com.percyvalmasuku.txagg.ingestion.application.SourcePage;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.util.List;
import java.util.Optional;

/**
 * {@code POS}: {@code Link} header with {@code rel="next"}, built on {@code startingAfter}. The
 * cursor is the last {@code saleId} read; absent means no {@code startingAfter}. Whether the
 * source sent a {@code rel="next"} link does not matter: the next fetch may simply be empty.
 */
public final class AfterIdPosSource extends FakeSource {

    private final int limit;

    public AfterIdPosSource(int limit) {
        super(Source.POS);
        this.limit = limit;
    }

    @Override
    protected SourcePage page(List<Entry> arrivals, Optional<String> cursor) {
        int from = 0;
        if (cursor.isPresent()) {
            from = -1;
            for (int i = 0; i < arrivals.size(); i++) {
                if (cursor.get().equals(arrivals.get(i).candidate().sourceTxnId())) {
                    from = i + 1;
                    break;
                }
            }
            if (from < 0) {
                throw new IllegalArgumentException("unknown startingAfter");
            }
        }
        List<Entry> sales = arrivals.subList(Math.min(from, arrivals.size()), Math.min(from + limit, arrivals.size()));
        if (sales.isEmpty()) {
            return SourcePage.empty();
        }
        return SourcePage.of(
                sales.stream().map(Entry::candidate).toList(), sales.getLast().candidate().sourceTxnId());
    }
}
