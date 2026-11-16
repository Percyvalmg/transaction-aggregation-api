package com.percyvalmasuku.txagg.mocks.card;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Makes synthetic card records. A record is a pure function of the seed and its sequence number in
 * the source's arrival order, plus the transaction time the caller chooses; so a restart, or a test,
 * with the same seed reproduces the same records.
 */
public final class CardRecordFactory {

    /** Synthetic merchants. Their codes cover several taxonomy categories, on purpose. */
    record Merchant(String name, String mcc) {}

    static final List<Merchant> MERCHANTS = List.of(
            new Merchant("Lekker Telecoms", "4814"), // Telecoms & internet
            new Merchant("Highveld Fuel Stop", "5541"), // Fuel & transport
            new Merchant("Karoo Garage", "5542"), // Fuel & transport
            new Merchant("Bulk Basics Wholesale", "5300"), // Stock & supplies
            new Merchant("Ubuntu Hardware", "5251"), // Vehicle & equipment
            new Merchant("Fix-It Auto Repairs", "7538"), // Vehicle & equipment
            new Merchant("Skyline Air", "4511"), // Travel & entertainment
            new Merchant("Garden Route Lodge", "7011"), // Travel & entertainment
            new Merchant("Bo-Kaap Bistro", "5812"), // Travel & entertainment
            new Merchant("Paws Vet Clinic", "0742"), // leading zero
            new Merchant("Toy Box Hobbies", "5945")); // no likely mapping: Uncategorised

    private static final long SOURCE_SALT = 0x43415244L; // "CARD"
    private static final long MIN_AMOUNT_MINOR = 500;
    private static final long MAX_AMOUNT_MINOR = 300_000;

    private final long seed;

    public CardRecordFactory(long seed) {
        this.seed = seed;
    }

    /**
     * @param sequence position in the source's arrival order, from 1, shared by all customers
     * @param transactedAt transaction time, kept to the second
     */
    public CardTransaction create(long sequence, Instant transactedAt) {
        SplittableRandom random = new SplittableRandom(mix(seed, SOURCE_SALT, sequence));
        // Walking the list by sequence guarantees every merchant appears in any run of records.
        Merchant merchant = MERCHANTS.get((int) Math.floorMod(sequence + seed, (long) MERCHANTS.size()));
        boolean refund = random.nextInt(8) == 0;
        long amountMinor = random.nextLong(MIN_AMOUNT_MINOR, MAX_AMOUNT_MINOR + 1);
        int lastFour = random.nextInt(10_000);
        return new CardTransaction(
                "CRD-%08d".formatted(sequence),
                amountMinor,
                "ZAR",
                refund ? CardTransaction.Type.REFUND : CardTransaction.Type.PURCHASE,
                DateTimeFormatter.ISO_INSTANT.format(transactedAt.truncatedTo(ChronoUnit.SECONDS)),
                merchant.name(),
                merchant.mcc(),
                "XXXX-XXXX-XXXX-%04d".formatted(lastFour));
    }

    private static long mix(long seed, long salt, long sequence) {
        long h = seed * 0x9E3779B97F4A7C15L;
        h = (h ^ salt) * 0xBF58476D1CE4E5B9L;
        h = (h ^ sequence) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }
}
