package com.percyvalmasuku.txagg.ingestion.application.fakes;

import com.percyvalmasuku.txagg.ingestion.application.SourcePage;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

/**
 * {@code EFT}: opaque token ({@code after} in the request, {@code next} in the body). The cursor is
 * the {@code next} token verbatim; absent means no {@code after}. Only the fake can read its token.
 */
public final class OpaqueTokenEftSource extends FakeSource {

    private final int limit;

    public OpaqueTokenEftSource(int limit) {
        super(Source.EFT);
        this.limit = limit;
    }

    @Override
    protected SourcePage page(List<Entry> arrivals, Optional<String> cursor) {
        int from = cursor.map(OpaqueTokenEftSource::decode).orElse(0);
        int to = Math.min(from + limit, arrivals.size());
        if (from >= to) {
            return SourcePage.empty();
        }
        return SourcePage.of(arrivals.subList(from, to).stream().map(Entry::candidate).toList(), encode(to));
    }

    private static String encode(int offset) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("eft-offset-" + offset).getBytes(StandardCharsets.UTF_8));
    }

    private static int decode(String token) {
        String text = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
        return Integer.parseInt(text.substring("eft-offset-".length()));
    }
}
