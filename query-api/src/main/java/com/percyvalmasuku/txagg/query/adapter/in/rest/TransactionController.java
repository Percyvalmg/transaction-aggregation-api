package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.adapter.out.persistence.TaxonomyQuery;
import com.percyvalmasuku.txagg.query.adapter.out.persistence.TransactionByIdQuery;
import com.percyvalmasuku.txagg.query.application.ApplyTransition;
import com.percyvalmasuku.txagg.query.application.Transition;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Clock;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

/**
 * One of the customer's own transactions by its id (FR40), and the customer's override of its
 * category (FR19, FR20). The customer is the token's {@code customer_id} claim; a transaction of
 * another customer is not found, exactly as an id nobody has (AD-10). The override is a write, so it
 * goes through {@link ApplyTransition}, the one writer of the read model and its rollups (AD-9).
 */
@RestController
@Tag(name = "Transactions")
public class TransactionController {

    private static final Logger log = LoggerFactory.getLogger(TransactionController.class);

    private static final String ID_DESCRIPTION = "The transaction's id; anything but a UUID is a bad-request.";
    private static final String NOT_FOUND_DESCRIPTION =
            "not-found: no transaction of mine has this id, whether or not another customer's has";
    private static final String PROBLEM_SCHEMA = "#/components/schemas/Problem";
    private static final String CATEGORY_CODE = "categoryCode";

    private final TransactionByIdQuery query;
    private final TaxonomyQuery taxonomy;
    private final ApplyTransition applyTransition;
    private final Clock clock;
    private final ZoneId businessZone;

    /** @param businessZone the zone whose offset {@code transactedAt} is shown at ({@code txagg.business-zone}) */
    public TransactionController(
            TransactionByIdQuery query, TaxonomyQuery taxonomy, ApplyTransition applyTransition, Clock clock,
            ZoneId businessZone) {
        this.query = query;
        this.taxonomy = taxonomy;
        this.applyTransition = applyTransition;
        this.clock = clock;
        this.businessZone = businessZone;
    }

    @Operation(
            operationId = "getTransaction",
            summary = "Get one of my transactions",
            description = "The transaction in the same shape as an item of GET /transactions.")
    @ApiResponse(responseCode = "200", description = "The transaction.")
    @ApiResponse(responseCode = "404", description = NOT_FOUND_DESCRIPTION,
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(ref = PROBLEM_SCHEMA)))
    @GetMapping(path = "/transactions/{id}", version = "1", produces = MediaType.APPLICATION_JSON_VALUE)
    public TransactionView get(
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = ID_DESCRIPTION, schema = @Schema(type = "string", format = "uuid"))
                    @PathVariable("id") String id) {
        return view(CurrentCustomer.of(jwt), transactionId(id));
    }

    @Operation(
            operationId = "overrideCategory",
            summary = "Set the category of one of my transactions",
            description = "Sets the category I choose, whatever the transaction's status (PENDING included):"
                    + " it becomes OVERRIDDEN, every aggregate counts it under that category, and no later"
                    + " categorisation changes it. Choosing the category it is already overridden to changes"
                    + " nothing. There is no history of overrides and no way to remove one.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = CategoryOverrideRequest.class))))
    @ApiResponse(responseCode = "200", description = "The transaction with the category I chose.")
    @ApiResponse(responseCode = "404", description = NOT_FOUND_DESCRIPTION,
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(ref = PROBLEM_SCHEMA)))
    @ApiResponse(responseCode = "415", description = "unsupported-media-type: the body is not application/json",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(ref = PROBLEM_SCHEMA)))
    @ApiResponse(responseCode = "422", description = "unknown-category: the category code is not in the taxonomy",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(ref = PROBLEM_SCHEMA)))
    @PutMapping(path = "/transactions/{id}/category", version = "1", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public TransactionView overrideCategory(
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = ID_DESCRIPTION, schema = @Schema(type = "string", format = "uuid"))
                    @PathVariable("id") String id,
            @RequestBody JsonNode body) {
        UUID transactionId = transactionId(id);
        String categoryCode = categoryCode(body)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST));
        if (!taxonomy.hasCategory(categoryCode)) {
            throw new UnknownCategoryException();
        }
        UUID customer = CurrentCustomer.of(jwt);
        // A transaction that is not the customer's is left as it is; the read below answers 404 for it.
        ApplyTransition.Outcome outcome =
                applyTransition.apply(Transition.overridden(transactionId, customer, categoryCode, clock.instant()));
        // Ids, the chosen code and the outcome only (NFR5); UNCHANGED also covers an id that is not the customer's.
        log.atInfo()
                .setMessage("Category override applied")
                .addKeyValue("transactionId", transactionId)
                .addKeyValue("customerId", customer)
                .addKeyValue(CATEGORY_CODE, categoryCode)
                .addKeyValue("outcome", outcome)
                .log();
        return view(customer, transactionId);
    }

    private static UUID transactionId(String id) {
        return parseId(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST));
    }

    private TransactionView view(UUID customer, UUID transactionId) {
        return query.find(customer, transactionId)
                .map(row -> TransactionView.of(row, businessZone))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    /**
     * The {@code categoryCode} member of {@code body} when it is a JSON string that is not blank;
     * empty for anything else, so a number or a boolean is refused rather than coerced.
     */
    static Optional<String> categoryCode(JsonNode body) {
        if (body == null || !body.isObject()) {
            return Optional.empty();
        }
        JsonNode code = body.get(CATEGORY_CODE);
        return code != null && code.isString() && !code.asString().isBlank()
                ? Optional.of(code.asString())
                : Optional.empty();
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
