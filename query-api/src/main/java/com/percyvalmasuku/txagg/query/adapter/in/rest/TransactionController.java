package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.adapter.out.persistence.TransactionByIdQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * One of the customer's own transactions by its id (FR40). The customer is the token's
 * {@code customer_id} claim; a transaction of another customer is not found, exactly as an id
 * nobody has (AD-10).
 */
@RestController
@Tag(name = "Transactions")
public class TransactionController {

    private final TransactionByIdQuery query;
    private final ZoneId businessZone;

    /** @param businessZone the zone whose offset {@code transactedAt} is shown at ({@code txagg.business-zone}) */
    public TransactionController(TransactionByIdQuery query, ZoneId businessZone) {
        this.query = query;
        this.businessZone = businessZone;
    }

    @Operation(
            operationId = "getTransaction",
            summary = "Get one of my transactions",
            description = "The transaction in the same shape as an item of GET /transactions.")
    @ApiResponse(responseCode = "200", description = "The transaction.")
    @ApiResponse(responseCode = "404",
            description = "not-found: no transaction of mine has this id, whether or not another customer's has",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(ref = "#/components/schemas/Problem")))
    @GetMapping(path = "/transactions/{id}", version = "1", produces = MediaType.APPLICATION_JSON_VALUE)
    public TransactionView get(
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "The transaction's id; anything but a UUID is a bad-request.",
                            schema = @Schema(type = "string", format = "uuid"))
                    @PathVariable("id") String id) {
        UUID transactionId = parseId(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST));
        return query.find(CurrentCustomer.of(jwt), transactionId)
                .map(row -> TransactionView.of(row, businessZone))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    /**
     * The UUID {@code value} spells in its canonical 8-4-4-4-12 form, in either letter case; empty
     * for anything else, including forms {@link UUID#fromString} also accepts, such as {@code 1-1-1-1-1}.
     */
    static Optional<UUID> parseId(String value) {
        try {
            UUID id = UUID.fromString(value);
            return id.toString().equals(value.toLowerCase(Locale.ROOT)) ? Optional.of(id) : Optional.empty();
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }
    }
}
