package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.adapter.out.persistence.SpendQuery;
import com.percyvalmasuku.txagg.query.domain.DateRange;
import com.percyvalmasuku.txagg.query.domain.Granularity;
import com.percyvalmasuku.txagg.query.domain.SpendByPeriod;
import com.percyvalmasuku.txagg.query.domain.SpendBySource;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The customer's spend over time and by source (FR26, FR27, FR29), computed from the daily rollups
 * only (AD-9) by {@link SpendQuery}, whose spend rule also gives spend by category its totals. The
 * customer is the token's {@code customer_id} claim.
 */
@RestController
@Tag(name = "Aggregates")
public class SpendController {

    private static final String SPEND_RULE = "Spend is debits categorised to a category that counts toward "
            + "spend (UNCATEGORISED counts, TRANSFERS does not); debits still awaiting categorisation are reported "
            + "beside it as awaitingCategorisation, in no spend figure. Credits are in neither. One block per "
            + "currency with no conversion. Days are business dates in the business zone (Africa/Johannesburg by "
            + "default).";

    private final SpendQuery spend;

    public SpendController(SpendQuery spend) {
        this.spend = spend;
    }

    @Operation(
            operationId = "getSpendByPeriod",
            summary = "Get my spend by period",
            description = "Spend and debits awaiting categorisation per period. " + SPEND_RULE + " Every period "
                    + "of the range is listed, those without spend at zero, and a period cut by the range carries "
                    + "its actual start and end.")
    @GetMapping(path = "/aggregates/spend/by-period", version = "1", produces = MediaType.APPLICATION_JSON_VALUE)
    public SpendByPeriodView byPeriod(
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = AggregateParameters.FROM_DESCRIPTION, example = "2026-11-01")
                    @RequestParam(AggregateParameters.FROM) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate from,
            @Parameter(description = AggregateParameters.TO_DESCRIPTION, example = "2026-11-30")
                    @RequestParam(AggregateParameters.TO) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate to,
            @Parameter(description = AggregateParameters.GRANULARITY_DESCRIPTION,
                            schema = @Schema(type = "string", allowableValues = {"day", "week", "month"}))
                    @RequestParam(AggregateParameters.GRANULARITY) String granularity) {
        DateRange range = AggregateParameters.range(from, to);
        Granularity periods = AggregateParameters.granularityOf(granularity);
        return SpendByPeriodView.of(range, periods,
                SpendByPeriod.of(range, periods, spend.dailySpend(CurrentCustomer.of(jwt), range)));
    }

    @Operation(
            operationId = "getSpendBySource",
            summary = "Get my spend by source",
            description = "Spend and debits awaiting categorisation per source the money left through. "
                    + SPEND_RULE + " Only sources with spend or debits awaiting categorisation are listed.")
    @GetMapping(path = "/aggregates/spend/by-source", version = "1", produces = MediaType.APPLICATION_JSON_VALUE)
    public SpendBySourceView bySource(
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = AggregateParameters.FROM_DESCRIPTION, example = "2026-11-01")
                    @RequestParam(AggregateParameters.FROM) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate from,
            @Parameter(description = AggregateParameters.TO_DESCRIPTION, example = "2026-11-30")
                    @RequestParam(AggregateParameters.TO) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate to) {
        DateRange range = AggregateParameters.range(from, to);
        return SpendBySourceView.of(range, SpendBySource.of(spend.dailySpend(CurrentCustomer.of(jwt), range)));
    }
}
