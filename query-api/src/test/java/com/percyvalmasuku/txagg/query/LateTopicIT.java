package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.percyvalmasuku.txagg.contracts.Topics;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;

/**
 * {@code query-api} starts before ingestion-service has declared {@code txagg.transaction.ingested.v1}
 * on a broker that creates no topic itself: it stays live throughout and starts consuming once the
 * topic exists, without a restart.
 */
class LateTopicIT {

    private static final Duration PATIENCE = Duration.ofSeconds(90);

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();
    private static final KafkaContainer KAFKA = Messaging.kafka();
    private static final GenericContainer<?> REGISTRY = Messaging.registry();

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Test
    void serviceStaysLiveWithoutTheTopicAndConsumesOnceItIsCreated() throws Exception {
        try (Admin admin = Messaging.admin(KAFKA)) {
            assertThatThrownBy(() -> admin.describeTopics(List.of(Topics.TRANSACTION_INGESTED)).allTopicNames().get())
                    .hasCauseInstanceOf(UnknownTopicOrPartitionException.class);
        }
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.put("txagg.kafka.bootstrap-servers", KAFKA.getBootstrapServers());
        properties.put("txagg.registry.url", Messaging.registryUrl(REGISTRY));
        properties.put("server.port", 0);
        List<Integer> liveness = new CopyOnWriteArrayList<>();
        ScheduledExecutorService probe = Executors.newSingleThreadScheduledExecutor();
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(QueryApiApplication.class)
                .run(QueryDatabase.arguments(properties))) {
            URI uri = URI.create("http://localhost:" + context.getEnvironment().getProperty("local.server.port")
                    + "/actuator/health/liveness");
            probe.scheduleWithFixedDelay(() -> liveness.add(status(uri)), 0, 500, TimeUnit.MILLISECONDS);

            // Long enough for the listener to have polled for the missing topic several times.
            await().during(Duration.ofSeconds(10)).atMost(PATIENCE)
                    .until(() -> liveness.stream().allMatch(code -> code == 200));
            Messaging.createIngestedTopic(KAFKA);
            UUID customer = UUID.randomUUID();
            UUID transaction = UUID.randomUUID();
            try (var producer = Messaging.avroProducer(KAFKA, REGISTRY)) {
                Messaging.send(producer, customer.toString(), Messaging.event(
                        customer, transaction, new BigDecimal("5.0000"), Instant.parse("2026-11-16T10:00:00Z")));
            }

            await().atMost(PATIENCE).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> assertThat(
                            DATABASE.asAdmin("select count(*) from query.read_transaction where transaction_id = '"
                                    + transaction + "'"))
                    .containsExactly("1"));
            // Stopped before the context closes: a probe of a server shutting down proves nothing.
            probe.shutdown();
            probe.awaitTermination(10, TimeUnit.SECONDS);
        } finally {
            probe.shutdownNow();
            probe.awaitTermination(10, TimeUnit.SECONDS);
        }

        assertThat(liveness).as("liveness polled throughout").hasSizeGreaterThan(20).containsOnly(200);
    }

    private static int status(URI uri) {
        try {
            return HTTP.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).GET().build(),
                            HttpResponse.BodyHandlers.discarding())
                    .statusCode();
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return -1;
        }
    }
}
