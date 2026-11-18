package com.percyvalmasuku.txagg.mocks.cashvoucher;

import com.percyvalmasuku.txagg.mocks.cashvoucher.CashVoucherEvent.EventType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Makes synthetic cash-voucher events. An event is a pure function of the seed and its {@code seq}
 * in the source's arrival order, plus the time the caller chooses; so a restart, or a test, with
 * the same seed reproduces the same events.
 */
public final class CashVoucherRecordFactory {

    /** A synthetic voucher event kind: its type and outlet. */
    record Kind(EventType eventType, String outlet) {}

    /**
     * Synthetic kinds: voucher purchases ({@code ISSUED}) and redemptions ({@code REDEEMED}) at
     * retail and spaza-style outlets. Every name is made up.
     */
    static final List<Kind> KINDS = List.of(
            new Kind(EventType.ISSUED, "Demo Cash Outlet 12"),
            new Kind(EventType.REDEEMED, "Demo Cash Outlet 12"),
            new Kind(EventType.ISSUED, "Kasi Corner Spaza"),
            new Kind(EventType.ISSUED, "Demo Retail Supermarket"),
            new Kind(EventType.REDEEMED, "Demo Retail Supermarket"),
            new Kind(EventType.ISSUED, "Ubuntu Spaza Shop"),
            new Kind(EventType.REDEEMED, "Demo Cash Outlet 7"),
            new Kind(EventType.ISSUED, "Demo Fuel Forecourt Shop"));

    private static final long SOURCE_SALT = 0x4356L; // "CV"
    private static final long MIN_VALUE_MINOR = 1_000;
    private static final long MAX_VALUE_MINOR = 500_000;

    private final long seed;

    public CashVoucherRecordFactory(long seed) {
        this.seed = seed;
    }

    /**
     * @param seq position in the source's arrival order, from 1, shared by all customers
     * @param at the event time, given in epoch milliseconds
     */
    public CashVoucherEvent create(long seq, Instant at) {
        SplittableRandom random = new SplittableRandom(mix(seed, SOURCE_SALT, seq));
        // Walking the list by seq guarantees every kind appears in any run of events.
        Kind kind = KINDS.get((int) Math.floorMod(seq + seed, (long) KINDS.size()));
        long valueMinor = random.nextLong(MIN_VALUE_MINOR, MAX_VALUE_MINOR + 1);
        return new CashVoucherEvent(
                "CV-%08d".formatted(seq),
                seq,
                BigDecimal.valueOf(valueMinor, 2),
                "ZAR",
                kind.eventType(),
                at.toEpochMilli(),
                kind.outlet());
    }

    private static long mix(long seed, long salt, long seq) {
        long h = seed * 0x9E3779B97F4A7C15L;
        h = (h ^ salt) * 0xBF58476D1CE4E5B9L;
        h = (h ^ seq) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }
}
