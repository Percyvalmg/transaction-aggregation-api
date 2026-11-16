package com.percyvalmasuku.txagg.ingestion.application.fakes;

import com.percyvalmasuku.txagg.ingestion.application.SourcePage;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.util.List;
import java.util.Optional;

/**
 * {@code CARD}: page number ({@code page}, {@code size}). The cursor is {@code <page>:<position>}:
 * fetch {@code page}, drop its first {@code position} records; the next cursor is
 * {@code <page+1>:0} when the page was full, else {@code <page>:<count>}.
 */
public final class PageNumberCardSource extends FakeSource {

    private final int size;

    public PageNumberCardSource(int size) {
        super(Source.CARD);
        this.size = size;
    }

    @Override
    protected SourcePage page(List<Entry> arrivals, Optional<String> cursor) {
        int page = 0;
        int position = 0;
        if (cursor.isPresent()) {
            String[] parts = cursor.get().split(":");
            page = Integer.parseInt(parts[0]);
            position = Integer.parseInt(parts[1]);
        }
        // What the source returns for ?page=<page>&size=<size>.
        List<Entry> content = arrivals.subList(
                Math.min(page * size, arrivals.size()), Math.min((page + 1) * size, arrivals.size()));
        if (content.size() <= position) {
            return SourcePage.empty();
        }
        String next = content.size() == size ? (page + 1) + ":0" : page + ":" + content.size();
        return SourcePage.of(
                content.subList(position, content.size()).stream().map(Entry::candidate).toList(), next);
    }
}
