package com.percyvalmasuku.txagg.mocks.pos;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Makes synthetic POS sales. A sale is a pure function of the seed and its sequence number in the
 * source's arrival order, plus the time the caller chooses; so a restart, or a test, with the same
 * seed reproduces the same sales.
 */
public final class PosRecordFactory {

    /** The source's offset: South African Standard Time. */
    static final ZoneOffset SOURCE_OFFSET = ZoneOffset.ofHours(2);

    /** Whole seconds and the {@code +02:00} offset, for example {@code 2026-11-16T12:15:30+02:00}. */
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssXXX");

    /**
     * A synthetic sale kind, from the merchant's point of view.
     *
     * @param credit money in (positive amount) when true, money out (negative) when false
     */
    record Kind(boolean credit, String itemSummary) {}

    /**
     * Synthetic kinds: settlement credits and counter sales (money in), refunds and acquirer or
     * terminal fees (money out). Every name is made up.
     */
    static final List<Kind> KINDS = List.of(
            new Kind(true, "Card settlement batch"),
            new Kind(true, "Counter sale - groceries"),
            new Kind(false, "Refund - returned item"),
            new Kind(true, "QR payment settlement"),
            new Kind(false, "Acquirer fee"),
            new Kind(true, "Cash sales settlement"),
            new Kind(true, "Counter sale - hardware"),
            new Kind(false, "Terminal rental fee"));

    private static final long SOURCE_SALT = 0x504F53L; // "POS"
    private static final long MIN_AMOUNT_MINOR = 1_000;
    private static final long MAX_AMOUNT_MINOR = 500_000;
    private static final int TERMINALS = 12;

    private final long seed;

    public PosRecordFactory(long seed) {
        this.seed = seed;
    }

    /**
     * @param seq position in the source's arrival order, from 1, shared by all merchants
     * @param at the sale time, written at {@code +02:00} to the whole second
     */
    public PosSale create(long seq, Instant at) {
        SplittableRandom random = new SplittableRandom(mix(seed, SOURCE_SALT, seq));
        // Walking the list by seq guarantees every kind appears in any run of sales.
        Kind kind = KINDS.get((int) Math.floorMod(seq + seed, (long) KINDS.size()));
        BigDecimal amount = BigDecimal.valueOf(random.nextLong(MIN_AMOUNT_MINOR, MAX_AMOUNT_MINOR + 1), 2);
        return new PosSale(
                "POS-%06d".formatted(seq),
                (kind.credit() ? amount : amount.negate()).toPlainString(),
                "ZAR",
                at.truncatedTo(ChronoUnit.SECONDS).atOffset(SOURCE_OFFSET).format(TIMESTAMP),
                "T-%04d".formatted(random.nextInt(1, TERMINALS + 1)),
                kind.itemSummary());
    }

    private static long mix(long seed, long salt, long seq) {
        long h = seed * 0x9E3779B97F4A7C15L;
        h = (h ^ salt) * 0xBF58476D1CE4E5B9L;
        h = (h ^ seq) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }
}
