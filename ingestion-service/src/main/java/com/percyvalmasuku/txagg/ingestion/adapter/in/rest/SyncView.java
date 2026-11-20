package com.percyvalmasuku.txagg.ingestion.adapter.in.rest;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import com.percyvalmasuku.txagg.ingestion.domain.SourceSyncStatus;
import com.percyvalmasuku.txagg.ingestion.domain.Sync;
import com.percyvalmasuku.txagg.ingestion.domain.SyncFailureReason;
import com.percyvalmasuku.txagg.ingestion.domain.SyncStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

/**
 * One sync as the API shows it. Nulls are written, not omitted.
 *
 * @param status {@code COMPLETE} means ingested and published, not necessarily categorised
 * @param requestedAt ISO 8601 with the offset of the business zone
 * @param completedAt ISO 8601 with the offset of the business zone; null while in progress
 * @param sources one entry per source
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record SyncView(
        UUID id,
        @Schema(description = "COMPLETE means ingested and published, not necessarily categorised.") SyncStatus status,
        @Schema(type = "string", format = "date-time", example = "2026-11-20T10:15:30.123+02:00") String requestedAt,
        @Schema(types = {"string", "null"}, format = "date-time", example = "2026-11-20T10:15:34.456+02:00")
                String completedAt,
        List<SourceView> sources) {

    /**
     * One source of the sync.
     *
     * @param failureReason a code, set when the source failed; null otherwise, and null for a source
     *     failed because the service restarted
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record SourceView(
            Source source,
            SourceSyncStatus status,
            @Schema(types = {"string", "null"},
                    description = "Set when the source FAILED; null for a source failed because the service restarted.")
                    SyncFailureReason failureReason) {}

    /** The view of {@code sync}, its times at the offset of {@code businessZone}. */
    public static SyncView of(Sync sync, ZoneId businessZone) {
        return new SyncView(
                sync.id(),
                sync.status(),
                format(sync.requestedAt(), businessZone),
                sync.completedAt() == null ? null : format(sync.completedAt(), businessZone),
                sync.sources().stream()
                        .map(source -> new SourceView(source.source(), source.status(), source.failureReason()))
                        .toList());
    }

    private static String format(Instant instant, ZoneId businessZone) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(instant.atZone(businessZone).toOffsetDateTime());
    }
}
