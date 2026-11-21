package com.percyvalmasuku.txagg.ingestion.adapter.in.rest;

import com.percyvalmasuku.txagg.ingestion.application.FindSync;
import com.percyvalmasuku.txagg.ingestion.application.RequestSync;
import com.percyvalmasuku.txagg.ingestion.domain.Sync;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * On-demand sync of the customer's own sources (FR9, FR10, AD-11). The customer is the token's
 * {@code customer_id} claim; nothing in the path, query or body names one.
 */
@RestController
@Tag(name = "Syncs")
public class SyncController {

    private final RequestSync requestSync;
    private final FindSync findSync;
    private final ZoneId businessZone;

    /** @param businessZone the zone whose offset the sync's times are shown at ({@code txagg.business-zone}) */
    public SyncController(RequestSync requestSync, FindSync findSync, ZoneId businessZone) {
        this.requestSync = requestSync;
        this.findSync = findSync;
        this.businessZone = businessZone;
    }

    @Operation(
            operationId = "requestSync",
            summary = "Sync my sources now",
            description = "Starts fetching every source for the caller and answers at once, before any source is "
                    + "fetched. Follow the Location until the status is no longer IN_PROGRESS. A caller has at "
                    + "most one sync in flight: while one is, this answers with that sync and its Location. "
                    + "Within the cooldown after a sync ended COMPLETE or PARTIAL it answers 429 with "
                    + "Retry-After in seconds; a FAILED sync starts no cooldown.")
    @ApiResponse(responseCode = "202",
            description = "The sync created, or the caller's sync already in flight; follow its Location.",
            headers = @Header(name = "Location", description = "/syncs/{id} of the sync.",
                    schema = @Schema(type = "string")))
    @ApiResponse(responseCode = "403", description = "forbidden: the token has no customer_id claim holding a "
            + "lower-case UUID, or its customer is not registered; no sync is created")
    @ApiResponse(responseCode = "429", description = "too-many-requests: within the cooldown after the caller's "
            + "last sync ended COMPLETE or PARTIAL; no sync is created",
            headers = @Header(name = "Retry-After", description = "Whole seconds until the cooldown ends, rounded up.",
                    schema = @Schema(type = "integer")))
    @PostMapping(path = "/syncs", version = "1", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SyncView> request(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        Sync sync = requestSync.request(CurrentCustomer.of(jwt));
        return ResponseEntity.accepted()
                .location(URI.create("/syncs/" + sync.id()))
                .body(SyncView.of(sync, businessZone));
    }

    @Operation(
            operationId = "getSync",
            summary = "Follow one of my syncs",
            description = "The overall status and one entry per source. COMPLETE means ingested and published, "
                    + "not necessarily categorised.")
    @ApiResponse(responseCode = "200", description = "The sync.")
    @ApiResponse(responseCode = "404", description = "not-found: no sync of the caller has this id")
    @GetMapping(path = "/syncs/{id}", version = "1", produces = MediaType.APPLICATION_JSON_VALUE)
    public SyncView get(
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "The id from the Location of POST /syncs.") @PathVariable("id") String id) {
        UUID customerId = CurrentCustomer.of(jwt);
        return parse(id)
                .flatMap(syncId -> findSync.find(syncId, customerId))
                .map(sync -> SyncView.of(sync, businessZone))
                .orElseThrow(SyncNotFoundException::new);
    }

    /** A malformed id names no sync: it is not found, like an unknown one. */
    private static Optional<UUID> parse(String id) {
        try {
            UUID parsed = UUID.fromString(id);
            return parsed.toString().equalsIgnoreCase(id) ? Optional.of(parsed) : Optional.empty();
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }
    }
}
