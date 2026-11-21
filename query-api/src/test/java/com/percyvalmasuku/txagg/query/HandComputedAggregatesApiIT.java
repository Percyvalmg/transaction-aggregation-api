package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.query.application.ApplyTransition;
import com.percyvalmasuku.txagg.query.application.Transition;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The four aggregate endpoints against totals worked out by hand (Story 4.4). The data set is
 * {@code hand-computed/transactions.csv}; the expected responses beside it were written by hand
 * ({@code workings.txt} shows the arithmetic), never produced by the code under test. Every amount
 * must equal the hand-computed one to four decimal places, and every other field exactly. Story 5.4
 * added customer overrides: such a transaction counts under the category the customer chose, and a
 * categorised event arriving after the override changes nothing.
 */
class HandComputedAggregatesApiIT {

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();
    private static final TestTokens TOKENS = TestTokens.start();
    private static final String FOLDER = "hand-computed/";
    private static final String RANGE = "from=2026-10-30&to=2026-11-02";
    private static final String FIRST_DAY = "from=2026-10-30&to=2026-10-30";
    private static final Pattern DECIMAL = Pattern.compile("-?\\d+\\.\\d+");
    private static final int PLACES = 4;
    private static final int COLUMNS = 10;
    private static final LocalDate FIRST = LocalDate.parse("2026-10-30");
    private static final LocalDate LAST = LocalDate.parse("2026-11-02");

    private static ApiContext api;
    private static ApplyTransition applyTransition;

    @BeforeAll
    static void start() {
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.putAll(TOKENS.properties());
        api = ApiContext.start(properties);
        applyTransition = api.bean(ApplyTransition.class);
    }

    @AfterAll
    static void stop() {
        if (api != null) {
            api.close();
        }
        TOKENS.close();
    }

    @Test
    void everyFigureOfTheFourEndpointsEqualsTheHandComputedOneBeforeAndAfterALateArrival() {
        UUID customer = UUID.randomUUID();
        List<Row> rows = dataSet();
        rows.stream().filter(row -> !row.late()).forEach(row -> apply(customer, row));

        // The first day is read before its late transaction arrives ...
        assertMatches(customer, "/aggregates/cash-flow", FIRST_DAY + "&granularity=day", "before-late/cash-flow-day");
        assertMatches(customer, "/aggregates/spend/by-period", FIRST_DAY + "&granularity=day",
                "before-late/spend-by-period-day");

        rows.stream().filter(Row::late).forEach(row -> apply(customer, row));

        // ... and includes it on the next read. The 01:00 Johannesburg debit is on 1 November by day.
        for (String granularity : List.of("day", "week", "month")) {
            assertMatches(customer, "/aggregates/cash-flow", RANGE + "&granularity=" + granularity,
                    "cash-flow-" + granularity);
            assertMatches(customer, "/aggregates/spend/by-period", RANGE + "&granularity=" + granularity,
                    "spend-by-period-" + granularity);
        }
        assertMatches(customer, "/aggregates/spend/by-category", RANGE, "spend-by-category");
        assertMatches(customer, "/aggregates/spend/by-source", RANGE, "spend-by-source");
    }

    @Test
    void theDataSetHoldsEveryCaseTheHandComputedTotalsMustCover() {
        List<Row> rows = dataSet();

        assertThat(rows.stream().map(Row::direction)).contains(ReadTransaction.Direction.values());
        assertThat(rows.stream().map(Row::source)).contains(ReadTransaction.Source.values());
        assertThat(rows.stream().map(Row::currency)).contains("ZAR", "USD");
        assertThat(rows.stream().map(Row::category)).contains("TRANSFERS", "UNCATEGORISED");
        assertThat(rows)
                .as("awaiting categorisation").anyMatch(row -> row.category().isEmpty())
                .as("late arrival").anyMatch(Row::late)
                .as("transfer credit").anyMatch(row -> row.category().equals("TRANSFERS")
                        && row.direction() == ReadTransaction.Direction.CREDIT)
                .as("pending credit").anyMatch(row -> row.category().isEmpty()
                        && row.direction() == ReadTransaction.Direction.CREDIT)
                .as("debit overridden out of spend into TRANSFERS").anyMatch(row -> row.override().equals("TRANSFERS")
                        && !row.category().isEmpty() && row.direction() == ReadTransaction.Direction.DEBIT)
                .as("pending debit overridden").anyMatch(row -> !row.override().isEmpty()
                        && row.category().isEmpty() && row.direction() == ReadTransaction.Direction.DEBIT)
                .as("before the range").anyMatch(row -> businessDate(row).isBefore(FIRST))
                .as("after the range").anyMatch(row -> businessDate(row).isAfter(LAST))
                .as("01:00 in Johannesburg, the UTC date the day before").anyMatch(row -> {
                    var local = row.transactedAt().atZone(ReadTransactions.JOHANNESBURG);
                    LocalDate utcDate = row.transactedAt().atZone(ZoneOffset.UTC).toLocalDate();
                    return local.getHour() == 1 && local.getMinute() == 0 && utcDate.isBefore(local.toLocalDate());
                });
    }

    private static LocalDate businessDate(Row row) {
        return row.transactedAt().atZone(ReadTransactions.JOHANNESBURG).toLocalDate();
    }

    private static void apply(UUID customer, Row row) {
        ReadTransaction ingested = ReadTransactions.pending(customer, row.source(), row.currency(), row.direction(),
                row.amount(), row.transactedAt());
        applyTransition.apply(Transition.ingested(ingested));
        if (!row.category().isEmpty()) {
            applyTransition.apply(Transition.categorised(ingested.categorised(row.category(), 1)));
        }
        if (!row.override().isEmpty()) {
            applyTransition.apply(Transition.overridden(
                    ingested.transactionId(), customer, row.override(), Instant.parse("2026-11-03T08:00:00Z")));
            // A later rule set's categorisation, of the old category or "no rule matched", must not undo it.
            String later = row.category().isEmpty() ? "UNCATEGORISED" : row.category();
            applyTransition.apply(Transition.categorised(ingested.categorised(later, 2)));
        }
    }

    private static void assertMatches(UUID customer, String path, String query, String expectedFile) {
        JsonNode actual;
        try {
            HttpResponse<String> response =
                    api.get(path + "?" + query, "Authorization", "Bearer " + TOKENS.forCustomer(customer));
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
            actual = JsonMapper.shared().readTree(response.body());
        } catch (Exception e) {
            throw new AssertionError(path + " failed", e);
        }
        assertMatches(expectedFile + ":", JsonMapper.shared().readTree(resource(expectedFile + ".json")), actual);
    }

    /** Same fields, same order of array items; decimal strings compared at four decimal places. */
    private static void assertMatches(String at, JsonNode expected, JsonNode actual) {
        if (expected.isObject()) {
            assertThat(actual.propertyNames()).as(at).containsExactlyInAnyOrderElementsOf(expected.propertyNames());
            expected.properties().forEach(
                    entry -> assertMatches(at + "/" + entry.getKey(), entry.getValue(), actual.get(entry.getKey())));
        } else if (expected.isArray()) {
            assertThat(actual.isArray()).as(at + " is an array").isTrue();
            assertThat(actual.size()).as(at + " items, actual " + actual).isEqualTo(expected.size());
            for (int i = 0; i < expected.size(); i++) {
                assertMatches(at + "/" + i, expected.get(i), actual.get(i));
            }
        } else if (expected.isString() && DECIMAL.matcher(expected.asString()).matches()) {
            assertThat(actual.isString()).as(at + " is a decimal string").isTrue();
            assertThat(fourPlaces(actual.asString(), RoundingMode.HALF_UP)).as(at)
                    .isEqualTo(fourPlaces(expected.asString(), RoundingMode.UNNECESSARY));
        } else {
            assertThat(actual).as(at).isEqualTo(expected);
        }
    }

    private static BigDecimal fourPlaces(String amount, RoundingMode rounding) {
        return new BigDecimal(amount).setScale(PLACES, rounding);
    }

    private static List<Row> dataSet() {
        return resource("transactions.csv").lines()
                .filter(line -> !line.isBlank() && !line.startsWith("#") && !line.startsWith("ref,"))
                .map(Row::parse)
                .toList();
    }

    private static String resource(String name) {
        try (InputStream in = HandComputedAggregatesApiIT.class.getClassLoader().getResourceAsStream(FOLDER + name)) {
            assertThat(in).as(FOLDER + name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * One line of {@code transactions.csv}; an empty category leaves the transaction pending, an empty
     * override leaves it as the categoriser decided.
     */
    private record Row(
            ReadTransaction.Source source, String currency, ReadTransaction.Direction direction, String amount,
            Instant transactedAt, String category, String override, boolean late) {

        static Row parse(String line) {
            String[] cells = line.split(",", -1);
            if (cells.length != COLUMNS) {
                throw new IllegalArgumentException(COLUMNS + " columns expected: " + line);
            }
            return new Row(ReadTransaction.Source.valueOf(cells[1]), cells[2],
                    ReadTransaction.Direction.valueOf(cells[3]), cells[4], Instant.parse(cells[5]), cells[6], cells[7],
                    switch (cells[8]) {
                        case "initial" -> false;
                        case "late" -> true;
                        default -> throw new IllegalArgumentException("arrival " + cells[8]);
                    });
        }
    }
}
