package com.percyvalmasuku.txagg.ingestion.application.fakes;

import com.percyvalmasuku.txagg.ingestion.domain.CanonicalCandidate;
import com.percyvalmasuku.txagg.ingestion.domain.Direction;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * Synthetic candidates, with the transaction time written the way each source writes it (Story
 * 1.2): {@code CARD} ISO 8601 in UTC, {@code EFT} South African local time without offset,
 * {@code CASH_VOUCHER} epoch milliseconds, {@code POS} ISO 8601 with {@code +02:00}.
 */
public final class Records {

    public static final ZoneId SOUTH_AFRICA = ZoneId.of("Africa/Johannesburg");

    /** Text no log line may contain. */
    public static final String SECRET_DESCRIPTION = "Synthetic groceries at Demo Spaza";

    public static final String CARD_REF = "****4821";

    private Records() {}

    public static CanonicalCandidate candidate(Source source, String id, Instant at) {
        return candidate(source, id, at, "123.45", "ZAR");
    }

    public static CanonicalCandidate candidate(Source source, String id, Instant at, String amount, String currency) {
        boolean card = source == Source.CARD;
        return new CanonicalCandidate(
                id,
                amount,
                currency,
                Direction.DEBIT,
                time(source, at),
                source == Source.EFT ? SOUTH_AFRICA : null,
                SECRET_DESCRIPTION,
                card ? "0742" : null,
                card ? CARD_REF : null);
    }

    private static String time(Source source, Instant at) {
        return switch (source) {
            case CARD -> DateTimeFormatter.ISO_INSTANT.format(at);
            case EFT -> DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(at.atZone(SOUTH_AFRICA).toLocalDateTime());
            case CASH_VOUCHER -> Long.toString(at.toEpochMilli());
            case POS -> DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(at.atOffset(ZoneOffset.ofHours(2)));
        };
    }
}
