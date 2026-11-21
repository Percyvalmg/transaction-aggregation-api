package com.percyvalmasuku.txagg.query.adapter.in.rest;

import com.percyvalmasuku.txagg.query.adapter.out.persistence.CashFlowQuery;
import com.percyvalmasuku.txagg.query.adapter.out.persistence.SpendByCategoryQuery;
import com.percyvalmasuku.txagg.query.domain.CashFlow;
import com.percyvalmasuku.txagg.query.domain.DateRange;
import com.percyvalmasuku.txagg.query.domain.Granularity;
import com.percyvalmasuku.txagg.query.domain.SpendByCategory;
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
 * The customer's aggregates (FR25, FR28, FR29, FR30), computed from the daily rollups only (AD-9). The customer
 * is the token's {@code customer_id} claim. Days are business dates in {@code txagg.business-zone}.
 */
@RestController
@Tag(name = "Aggregates")
public class AggregatesController {

    private final CashFlowQuery cashFlow;
    private final SpendByCategoryQuery spendByCategory;

    public AggregatesController(CashFlowQuery cashFlow, SpendByCategoryQuery spendByCategory) {
        this.cashFlow = cashFlow;
        this.spendByCategory = spendByCategory;
    }

    @Operation(
            operationId = "getCashFlow",
            summary = "Get my cash flow",
            description = "Money in (credits), money out (debits) and net (in minus out) per period, one block "
                    + "per currency with no conversion. Every transaction counts, whatever its status or category, "
                    + "including those awaiting categorisation and transfers. Days are business dates in the business "
                    + "zone (Africa/Johannesburg by default); every period of the range is listed, those without transactions at zero, and a period "
                    + "cut by the range carries its actual start and end.")
    @GetMapping(path = "/aggregates/cash-flow", version = "1", produces = MediaType.APPLICATION_JSON_VALUE)
    public CashFlowView cashFlow(
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = AggregateParameters.FROM_DESCRIPTION, example = "2026-11-01")
                    @RequestParam(AggregateParameters.FROM) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate from,
            @Parameter(description = AggregateParameters.TO_DESCRIPTION, example = "2026-11-30")
                    @RequestParam(AggregateParameters.TO) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate to,
            @Parameter(description = "Period length: a day, an ISO week (Monday to Sunday) or a calendar month.",
                            schema = @Schema(type = "string", allowableValues = {"day", "week", "month"}))
                    @RequestParam(AggregateParameters.GRANULARITY) String granularity) {
        DateRange range = AggregateParameters.range(from, to);
        Granularity periods = AggregateParameters.granularityOf(granularity);
        return CashFlowView.of(range, periods,
                CashFlow.of(range, periods, cashFlow.dailyTotals(CurrentCustomer.of(jwt), range)));
    }

    @Operation(
            operationId = "getSpendByCategory",
            summary = "Get my spend by category and group",
            description = "Spend per category group and category, one block per currency with no conversion. Spend "
                    + "is categorised debits in every category not excluded from spend: transfers are in no figure, "
                    + "Uncategorised counts, credits never do. Debits awaiting categorisation are reported as "
                    + "awaitingCategorisation beside totalSpend and are in no group or category. Only groups and "
                    + "categories with spend in the range are listed, in the taxonomy's display order. Days are "
                    + "business dates in the business zone (Africa/Johannesburg by default).")
    @GetMapping(path = "/aggregates/spend/by-category", version = "1", produces = MediaType.APPLICATION_JSON_VALUE)
    public SpendByCategoryView spendByCategory(
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = AggregateParameters.FROM_DESCRIPTION, example = "2026-11-01")
                    @RequestParam(AggregateParameters.FROM) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate from,
            @Parameter(description = AggregateParameters.TO_DESCRIPTION, example = "2026-11-30")
                    @RequestParam(AggregateParameters.TO) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate to) {
        DateRange range = AggregateParameters.range(from, to);
        return SpendByCategoryView.of(range,
                SpendByCategory.of(spendByCategory.lines(CurrentCustomer.of(jwt), range)));
    }
}
