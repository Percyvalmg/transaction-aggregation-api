package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import tools.jackson.databind.JsonNode;

/**
 * Isolation and recovery against the running stack: POS is failed through the mock's admin
 * endpoint, new records are emitted for all four sources, and the other three keep reaching
 * {@code GET /transactions} while their {@code success} counters rise and POS's
 * {@code failure}/{@code rejected} counters rise, while theirs stay flat and their breakers closed. Once POS is healed, with no other step, its
 * breaker closes by itself and the records that accumulated meanwhile appear, each exactly once.
 * Counters are read as an operator reads them, through Grafana.
 *
 * <p>Needs the stack started with {@code compose.e2e.yaml}, which shortens the poll interval, the
 * breaker's open wait and the OTLP export step. POS is failed for every customer, so no other e2e
 * class may run alongside this one.
 */
@Isolated
class SourceIsolationE2EIT {

    private static final String USER = "demo-courier";
    private static final String FAILED = "POS";
    private static final List<String> HEALTHY = List.of("CARD", "EFT", "CASH_VOUCHER");
    private static final Map<String, String> HEALTHY_BREAKERS =
            Map.of("CARD", "card", "EFT", "eft", "CASH_VOUCHER", "cash-voucher");
    private static final int EMITTED = 2;
    private static final Duration DEADLINE = Duration.ofMinutes(2);
    private static final Duration PAUSE = Duration.ofSeconds(2);

    private String token;
    private String customerId;

    @BeforeEach
    void everySourceNormal() {
        healPos();
        token = Keycloak.userToken(USER);
        customerId = Keycloak.claims(token).path("customer_id").asString();
        assertThat(customerId).as("customer_id claim of %s", USER).isNotBlank();
    }

    @AfterEach
    void healPos() {
        HttpResponse<String> response = Stack.delete(faults(FAILED));
        assertThat(response.statusCode()).as("DELETE %s faults", FAILED).isEqualTo(200);
    }

    @Test
    void aFailingSourceLeavesTheOtherThreeServedAndRecoversItsRecordsExactlyOnceByItself() {
        Map<String, Double> successes = HEALTHY.stream()
                .collect(Collectors.toMap(source -> source, source -> Prometheus.units(source, "success")));
        Map<String, Double> healthyFailures = HEALTHY.stream()
                .collect(Collectors.toMap(source -> source, source -> Prometheus.units(source, "failure|rejected")));
        double posFailed = Prometheus.units(FAILED, "failure|rejected");

        HttpResponse<String> failed = Stack.putJson(faults(FAILED), "{\"errorRate\":1}");
        assertThat(failed.statusCode()).as("PUT %s faults", FAILED).isEqualTo(200);

        // A past time no earlier run used: it tells this run's records apart in the customer's list.
        Instant transactedAt = Instant.now().minus(Duration.ofDays(1)).truncatedTo(ChronoUnit.SECONDS);
        for (String source : List.of("CARD", "EFT", "CASH_VOUCHER", FAILED)) {
            HttpResponse<String> emitted = Stack.postJson(Stack.mockSources() + "/admin/emit",
                    "{\"source\":\"" + source + "\",\"customerId\":\"" + customerId + "\",\"count\":" + EMITTED
                            + ",\"transactedAt\":\"" + transactedAt + "\"}");
            assertThat(emitted.statusCode()).as("emit %s", source).isEqualTo(200);
        }

        // The other three are ingested and served while POS fails.
        awaitTrue("CARD, EFT and CASH_VOUCHER records emitted while POS fails are listed",
                () -> HEALTHY.stream().allMatch(source -> emittedListed(source, transactedAt) == EMITTED));
        assertThat(emittedListed(FAILED, transactedAt)).as("POS records while POS fails").isZero();
        for (String source : HEALTHY) {
            awaitTrue(source + " success counter rises",
                    () -> Prometheus.units(source, "success") > successes.get(source));
        }
        awaitTrue("POS failure or rejected counter rises", () -> Prometheus.units(FAILED, "failure|rejected") > posFailed);
        awaitTrue("POS breaker is reported open", () -> Prometheus.breakerState("pos", "open") == 1);
        assertThat(emittedListed(FAILED, transactedAt)).as("POS records while POS fails").isZero();
        // POS's failure does not spill over: the other three neither fail nor open their breakers.
        for (String source : HEALTHY) {
            assertThat(Prometheus.units(source, "failure|rejected")).as("%s failure or rejected counter", source)
                    .isEqualTo(healthyFailures.get(source));
            assertThat(Prometheus.breakerState(HEALTHY_BREAKERS.get(source), "closed"))
                    .as("%s breaker is reported closed", source).isEqualTo(1);
        }
        double posSucceeded = Prometheus.units(FAILED, "success");

        // Healed: no other step. The breaker half-opens after its wait, closes, and POS catches up.
        healPos();
        awaitTrue("POS records that accumulated during the failure are listed",
                () -> emittedListed(FAILED, transactedAt) == EMITTED);
        List<JsonNode> items = WalkthroughIT.allTransactions(token);
        assertThat(items).extracting(item -> item.path("id").asString()).as("each id exactly once")
                .doesNotHaveDuplicates();
        for (String source : List.of("CARD", "EFT", "CASH_VOUCHER", FAILED)) {
            assertThat(count(items, source, transactedAt)).as("%s records of this run", source).isEqualTo(EMITTED);
        }
        awaitTrue("POS success counter rises after healing", () -> Prometheus.units(FAILED, "success") > posSucceeded);
        awaitTrue("POS breaker is reported closed", () -> Prometheus.breakerState("pos", "closed") == 1);
    }

    private static String faults(String source) {
        return Stack.mockSources() + "/admin/sources/" + source + "/faults";
    }

    private long emittedListed(String source, Instant transactedAt) {
        return count(WalkthroughIT.allTransactions(token), source, transactedAt);
    }

    private static long count(List<JsonNode> items, String source, Instant transactedAt) {
        return items.stream()
                .filter(item -> source.equals(item.path("source").asString()))
                .filter(item -> OffsetDateTime.parse(item.path("transactedAt").asString()).toInstant()
                        .equals(transactedAt))
                .count();
    }

    /**
     * Polls {@code condition} until it holds or the deadline passes, then asserts it. A probe that
     * fails on its own, such as a passing error of the metrics backend, is tried again until the
     * deadline; the last such failure is reported.
     */
    private static void awaitTrue(String description, BooleanSupplier condition) {
        Instant deadline = Instant.now().plus(DEADLINE);
        RuntimeException lastError = null;
        AssertionError lastFailure = null;
        while (Instant.now().isBefore(deadline)) {
            try {
                if (condition.getAsBoolean()) {
                    return;
                }
                lastFailure = null;
                lastError = null;
            } catch (AssertionError e) {
                lastFailure = e;
            } catch (RuntimeException e) {
                lastError = e;
            }
            LockSupport.parkNanos(PAUSE.toNanos());
        }
        Throwable last = lastFailure != null ? lastFailure : lastError;
        if (last != null) {
            throw new AssertionError(description + " within " + DEADLINE + ": the last probe failed", last);
        }
        assertThat(condition.getAsBoolean()).as("%s within %s", description, DEADLINE).isTrue();
    }
}
