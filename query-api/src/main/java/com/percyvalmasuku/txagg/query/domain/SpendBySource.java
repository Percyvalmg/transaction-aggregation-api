package com.percyvalmasuku.txagg.query.domain;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * The spend of one currency over a range, per source the money left through (FR27). Amounts of
 * different currencies are never added together.
 *
 * @param total the whole range: the sum of its sources
 * @param sources each source with spend or debits awaiting categorisation, in source order
 */
public record SpendBySource(String currency, Spend total, List<SourceSpend> sources) {

    public SpendBySource {
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(total, "total");
        sources = List.copyOf(sources);
    }

    /** The spend through one source. */
    public record SourceSpend(ReadTransaction.Source source, Spend spend) {}

    /** The spend of each currency among {@code daily}, in currency-code order; none without daily spend. */
    public static List<SpendBySource> of(List<DailySpend> daily) {
        Map<String, Map<ReadTransaction.Source, Spend>> byCurrency = new TreeMap<>();
        for (DailySpend day : daily) {
            byCurrency.computeIfAbsent(day.currency(), currency -> new EnumMap<>(ReadTransaction.Source.class))
                    .merge(day.source(), day.spend(), Spend::plus);
        }
        List<SpendBySource> blocks = new ArrayList<>(byCurrency.size());
        byCurrency.forEach((currency, bySource) -> blocks.add(new SpendBySource(
                currency,
                bySource.values().stream().reduce(Spend.ZERO, Spend::plus),
                bySource.entrySet().stream()
                        .map(entry -> new SourceSpend(entry.getKey(), entry.getValue()))
                        .toList())));
        return blocks;
    }
}
