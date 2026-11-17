package com.percyvalmasuku.txagg.mocks.eft;

import com.percyvalmasuku.txagg.mocks.eft.EftPayment.Indicator;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Makes synthetic EFT records. A record is a pure function of the seed and its sequence number in
 * the source's arrival order, plus the time the caller chooses; so a restart, or a test, with the
 * same seed reproduces the same records.
 */
public final class EftRecordFactory {

    /** The zone of {@code valueDateTime}, as the description fixes it. */
    static final ZoneId SOURCE_ZONE = ZoneId.of("Africa/Johannesburg");

    static final DateTimeFormatter VALUE_DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    /** A synthetic payment kind: its reference, counterparty and direction. */
    record Payment(String reference, String counterpartyName, Indicator indicator) {}

    /**
     * Synthetic payments. Their references carry keywords of several taxonomy categories, on
     * purpose: payroll, rent, tax, own-account transfers in both directions, utilities, insurance,
     * finance and income.
     */
    static final List<Payment> PAYMENTS = List.of(
            new Payment("Salary staff wages", "Demo Staff Payroll", Indicator.DR),
            new Payment("Monthly rent shop lease", "Mzansi Property Rentals", Indicator.DR),
            new Payment("SARS VAT return payment", "SARS", Indicator.DR),
            new Payment("SARS PAYE and UIF", "SARS", Indicator.DR),
            new Payment("Own account transfer to savings", "Own account transfer", Indicator.DR),
            new Payment("Own account transfer from savings", "Own account transfer", Indicator.CR),
            new Payment("Electricity municipal account", "City of Demo Municipality", Indicator.DR),
            new Payment("Business insurance premium", "Shield Business Insurance", Indicator.DR),
            new Payment("Loan repayment", "Ubuntu Business Finance", Indicator.DR),
            new Payment("Customer payment received", "Thandi Catering Co", Indicator.CR),
            new Payment("Interest received", "Demo Bank", Indicator.CR));

    private static final long SOURCE_SALT = 0x454654L; // "EFT"
    private static final long MIN_AMOUNT_MINOR = 1_000;
    private static final long MAX_AMOUNT_MINOR = 2_500_000;

    private final long seed;

    public EftRecordFactory(long seed) {
        this.seed = seed;
    }

    /**
     * @param sequence position in the source's arrival order, from 1, shared by all customers
     * @param at the payment time, kept to the second and given in South African local time
     */
    public EftPayment create(long sequence, Instant at) {
        SplittableRandom random = new SplittableRandom(mix(seed, SOURCE_SALT, sequence));
        // Walking the list by sequence guarantees every payment kind appears in any run of records.
        Payment payment = PAYMENTS.get((int) Math.floorMod(sequence + seed, (long) PAYMENTS.size()));
        long amountMinor = random.nextLong(MIN_AMOUNT_MINOR, MAX_AMOUNT_MINOR + 1);
        return new EftPayment(
                "EFT-%08d".formatted(sequence),
                BigDecimal.valueOf(amountMinor, 2).toPlainString(),
                "ZAR",
                payment.indicator(),
                VALUE_DATE_TIME.format(at.truncatedTo(ChronoUnit.SECONDS).atZone(SOURCE_ZONE)),
                payment.reference(),
                payment.counterpartyName());
    }

    private static long mix(long seed, long salt, long sequence) {
        long h = seed * 0x9E3779B97F4A7C15L;
        h = (h ^ salt) * 0xBF58476D1CE4E5B9L;
        h = (h ^ sequence) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }
}
