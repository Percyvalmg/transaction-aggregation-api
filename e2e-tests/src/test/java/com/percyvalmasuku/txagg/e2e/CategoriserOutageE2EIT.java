package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import tools.jackson.databind.JsonNode;

/**
 * A categoriser outage against the running stack: {@code categoriser-service} is stopped with
 * {@code docker compose stop}, new records are emitted for all four sources, and they are listed by
 * {@code GET /transactions} awaiting categorisation ({@code PENDING}, no category), never as
 * {@code UNCATEGORISED}. Once the container is started again, with no other step, each of them
 * becomes {@code CATEGORISED} and is listed exactly once.
 *
 * <p>The container is stopped for every customer, so no other e2e class may run alongside this
 * one; it is always started again when the test ends.
 */
@Isolated
class CategoriserOutageE2EIT {

    private static final String SERVICE = "categoriser-service";
    private static final String USER = "demo-salon";
    private static final int EMITTED = 2;
    private static final Duration DEADLINE = Duration.ofMinutes(3);

    @AfterEach
    void startCategoriser() {
        Stack.compose("start", SERVICE);
    }

    @Test
    void newTransactionsStayVisibleWhileTheCategoriserIsDownAndAreCategorisedOnceItIsBack() {
        String token = Keycloak.userToken(USER);
        String customerId = Keycloak.claims(token).path("customer_id").asString();
        assertThat(customerId).as("customer_id claim of %s", USER).isNotBlank();

        Stack.compose("stop", SERVICE);
        assertThat(Stack.compose("ps", "--status", "running", "--services")).as("running services")
                .doesNotContain(SERVICE);

        // A past time no earlier run used, and not the isolation test's: it tells this run's records apart.
        Instant transactedAt = Instant.now().minus(Duration.ofDays(2)).truncatedTo(ChronoUnit.SECONDS);
        for (String source : MockSources.SOURCES) {
            MockSources.emit(source, customerId, EMITTED, transactedAt);
        }

        Await.until("records emitted while the categoriser is stopped are listed", DEADLINE,
                () -> emitted(token, transactedAt).size() >= EMITTED * MockSources.SOURCES.size());
        assertThat(emitted(token, transactedAt)).as("records listed while the categoriser is stopped")
                .hasSize(EMITTED * MockSources.SOURCES.size())
                .allSatisfy(item -> {
                    assertThat(item.path("categorisationStatus").asString()).isEqualTo("PENDING");
                    assertThat(item.path("category").isNull()).as("category awaiting categorisation").isTrue();
                    assertThat(item.path("group").isNull()).as("group awaiting categorisation").isTrue();
                });

        Stack.compose("start", SERVICE);

        Await.until("records emitted during the outage are categorised", DEADLINE,
                () -> emitted(token, transactedAt).stream()
                        .allMatch(item -> "CATEGORISED".equals(item.path("categorisationStatus").asString())));
        List<JsonNode> items = WalkthroughIT.allTransactions(token);
        assertThat(items).extracting(item -> item.path("id").asString()).as("each id exactly once")
                .doesNotHaveDuplicates();
        for (String source : MockSources.SOURCES) {
            assertThat(MockSources.emitted(items, source, transactedAt)).as("%s records of this run", source)
                    .hasSize(EMITTED)
                    .allSatisfy(item -> {
                        assertThat(item.path("categorisationStatus").asString()).isEqualTo("CATEGORISED");
                        assertThat(item.path("category").path("code").asString()).isNotBlank();
                        assertThat(item.path("group").path("code").asString()).isNotBlank();
                    });
        }
    }

    /** This run's records of every source, as the customer's list shows them now. */
    private static List<JsonNode> emitted(String token, Instant transactedAt) {
        List<JsonNode> items = WalkthroughIT.allTransactions(token);
        List<JsonNode> emitted = new ArrayList<>();
        for (String source : MockSources.SOURCES) {
            emitted.addAll(MockSources.emitted(items, source, transactedAt));
        }
        return emitted;
    }
}
