package com.percyvalmasuku.txagg.ingestion.application.fakes;

import com.percyvalmasuku.txagg.ingestion.application.SourcePage;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.util.List;
import java.util.Optional;

/**
 * {@code CASH_VOUCHER}: sequence number ({@code sinceSeq}, {@code max}). The cursor is
 * {@code lastSeq} as decimal text; absent means {@code sinceSeq=0}. Sequence numbers run across
 * all customers of the source, so a customer's are increasing but not contiguous.
 */
public final class SequenceCashVoucherSource extends FakeSource {

    private final int max;

    public SequenceCashVoucherSource(int max) {
        super(Source.CASH_VOUCHER);
        this.max = max;
    }

    @Override
    protected SourcePage page(List<Entry> arrivals, Optional<String> cursor) {
        long sinceSeq = cursor.map(Long::parseLong).orElse(0L);
        List<Entry> events = arrivals.stream().filter(e -> e.seq() > sinceSeq).limit(max).toList();
        if (events.isEmpty()) {
            return SourcePage.empty();
        }
        return SourcePage.of(
                events.stream().map(Entry::candidate).toList(), Long.toString(events.getLast().seq()));
    }
}
