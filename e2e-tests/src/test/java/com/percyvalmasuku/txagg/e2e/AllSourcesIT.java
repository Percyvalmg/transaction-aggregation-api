package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** After start-up, a demo customer's list holds transactions of all four sources. */
class AllSourcesIT {

    private static final Duration ARRIVAL_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration POLL_PAUSE = Duration.ofSeconds(2);

    @Test
    void aDemoCustomersListGroupedBySourceHoldsAllFourSources() {
        String token = Keycloak.userToken("demo-salon");

        Map<String, Long> bySource = Map.of();
        Instant deadline = Instant.now().plus(ARRIVAL_TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            bySource = bySource(WalkthroughIT.allTransactions(token));
            if (bySource.size() == 4) {
                break;
            }
            LockSupport.parkNanos(POLL_PAUSE.toNanos());
        }

        assertThat(bySource).as("transactions of demo-salon by source after %s", ARRIVAL_TIMEOUT)
                .containsOnlyKeys("CARD", "EFT", "CASH_VOUCHER", "POS")
                .allSatisfy((source, count) -> assertThat(count).as(source).isPositive());
    }

    private static Map<String, Long> bySource(List<JsonNode> items) {
        return items.stream()
                .collect(Collectors.groupingBy(item -> item.path("source").asString(), Collectors.counting()));
    }
}
