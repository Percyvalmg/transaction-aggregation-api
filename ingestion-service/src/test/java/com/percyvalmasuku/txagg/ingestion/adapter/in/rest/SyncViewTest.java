package com.percyvalmasuku.txagg.ingestion.adapter.in.rest;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.ingestion.domain.Source;
import com.percyvalmasuku.txagg.ingestion.domain.SourceSyncStatus;
import com.percyvalmasuku.txagg.ingestion.domain.Sync;
import com.percyvalmasuku.txagg.ingestion.domain.SyncFailureReason;
import com.percyvalmasuku.txagg.ingestion.domain.SyncSource;
import com.percyvalmasuku.txagg.ingestion.domain.SyncStatus;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class SyncViewTest {

    private static final ZoneId JOHANNESBURG = ZoneId.of("Africa/Johannesburg");

    @Test
    void showsTimesAtTheBusinessZoneOffsetOneEntryPerSourceAndWritesNulls() {
        UUID id = UUID.randomUUID();
        Sync sync = new Sync(id, UUID.randomUUID(), SyncStatus.PARTIAL,
                Instant.parse("2026-11-20T22:30:00.123Z"), Instant.parse("2026-11-20T22:30:04Z"),
                List.of(new SyncSource(Source.CARD, SourceSyncStatus.DONE, null, 5),
                        new SyncSource(Source.POS, SourceSyncStatus.FAILED, SyncFailureReason.TIMEOUT, 0)));

        JsonNode json = JsonMapper.shared().valueToTree(SyncView.of(sync, JOHANNESBURG));

        assertThat(json.get("id").asString()).isEqualTo(id.toString());
        assertThat(json.get("status").asString()).isEqualTo("PARTIAL");
        assertThat(json.get("requestedAt").asString()).isEqualTo("2026-11-21T00:30:00.123+02:00");
        assertThat(json.get("completedAt").asString()).isEqualTo("2026-11-21T00:30:04+02:00");
        assertThat(json.get("sources")).hasSize(2);
        assertThat(json.at("/sources/0/source").asString()).isEqualTo("CARD");
        assertThat(json.at("/sources/0/status").asString()).isEqualTo("DONE");
        assertThat(json.at("/sources/0").has("failureReason")).as("null written").isTrue();
        assertThat(json.at("/sources/0/failureReason").isNull()).isTrue();
        assertThat(json.at("/sources/1/failureReason").asString()).isEqualTo("TIMEOUT");
        assertThat(json.has("customerId")).as("the customer is not repeated").isFalse();
        assertThat(json.at("/sources/0").has("lastOutboxId")).isFalse();
    }

    @Test
    void anUnfinishedSyncHasANullCompletionTime() {
        Sync sync = Sync.requested(UUID.randomUUID(), UUID.randomUUID(), Instant.parse("2026-11-20T10:00:00Z"),
                List.of(Source.CARD));

        JsonNode json = JsonMapper.shared().valueToTree(SyncView.of(sync, JOHANNESBURG));

        assertThat(json.has("completedAt")).isTrue();
        assertThat(json.get("completedAt").isNull()).isTrue();
        assertThat(json.at("/sources/0/status").asString()).isEqualTo("IN_PROGRESS");
    }
}
