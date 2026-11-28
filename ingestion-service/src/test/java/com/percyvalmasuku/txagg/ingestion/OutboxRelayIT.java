package com.percyvalmasuku.txagg.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import com.percyvalmasuku.txagg.ingestion.application.IngestionStore;
import com.percyvalmasuku.txagg.ingestion.application.OutboxRelay;
import com.percyvalmasuku.txagg.ingestion.domain.CanonicalTransaction;
import com.percyvalmasuku.txagg.ingestion.domain.Direction;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import com.percyvalmasuku.txagg.ingestion.adapter.out.metrics.MicrometerOutboxMetrics;
import io.apicurio.registry.serde.avro.AvroKafkaDeserializer;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.StreamSupport;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.Deserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;

/**
 * The outbox relay against PostgreSQL, Kafka and Apicurio Registry on the compose images, the
 * registry with the global {@code BACKWARD} rule (Story 1.5). Each test starts the service itself,
 * so a test can stop it and start it again on the same database.
 */
class OutboxRelayIT {

    private static final Duration SEND_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration PATIENCE = Duration.ofSeconds(60);
    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    private static final Duration LEASE = Duration.ofMinutes(2);

    private static final IngestionDatabase DATABASE = IngestionDatabase.fresh();
    private static final KafkaContainer KAFKA = new KafkaContainer(ComposeFile.image("kafka"))
            // As in compose: topics are declared by their producer, never created by the broker.
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");
    private static final GenericContainer<?> REGISTRY = new GenericContainer<>(ComposeFile.image("registry"))
            .withEnv("APICURIO_RULES_GLOBAL_COMPATIBILITY", "BACKWARD")
            .withExposedPorts(8080, 9000)
            .waitingFor(Wait.forHttp("/health/ready").forPort(9000).forStatusCode(200)
                    .withStartupTimeout(Duration.ofMinutes(2)));

    static {
        KAFKA.start();
        REGISTRY.start();
    }

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private final UUID customer = UUID.randomUUID();

    private static String registryUrl() {
        return "http://" + REGISTRY.getHost() + ":" + REGISTRY.getMappedPort(8080) + "/apis/registry/v3";
    }

    private static ConfigurableApplicationContext start(boolean relayScheduled) {
        return start(relayScheduled, Map.of());
    }

    private static ConfigurableApplicationContext start(boolean relayScheduled, Map<String, Object> extra) {
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.put("txagg.kafka.bootstrap-servers", KAFKA.getBootstrapServers());
        properties.put("txagg.registry.url", registryUrl());
        properties.put("spring.kafka.admin.auto-create", true);
        properties.put("txagg.outbox.relay.enabled", relayScheduled);
        properties.put("txagg.outbox.send-timeout", SEND_TIMEOUT.toSeconds() + "s");
        properties.putAll(extra);
        return new SpringApplicationBuilder(IngestionServiceApplication.class)
                .web(WebApplicationType.NONE)
                .run(IngestionDatabase.arguments(properties));
    }

    /** Before the first test the service has not migrated the database yet: there is nothing to empty. */
    @BeforeEach
    void emptyTheStore() throws Exception {
        if (DATABASE.asAdmin("select to_regclass('ingestion.outbox')").getFirst() != null) {
            DATABASE.asAdmin("truncate ingestion.outbox, ingestion.canonical_transaction, ingestion.source_cursor"
                    + " restart identity");
        }
    }

    private static final String DESCRIPTION = "Synthetic purchase";

    /** Stores one page of {@code count} new card transactions of this test's customer. */
    private void storePage(ConfigurableApplicationContext context, int count) {
        storePage(context, IntStream.range(0, count).mapToObj(_ -> DESCRIPTION).toList());
    }

    /** Stores one page of new card transactions of this test's customer, one per description. */
    private void storePage(ConfigurableApplicationContext context, List<String> descriptions) {
        IngestionStore store = context.getBean(IngestionStore.class);
        UUID holder = UUID.randomUUID();
        assertThat(store.claim(Source.CARD, customer, holder, NOW, NOW.plus(LEASE))).isPresent();
        List<CanonicalTransaction> page = IntStream.range(0, descriptions.size())
                .mapToObj(i -> new CanonicalTransaction(
                        Source.CARD, customer + "-" + i, customer, new BigDecimal("12.34"), "ZAR", Direction.DEBIT,
                        Instant.parse("2026-11-15T22:30:00.123Z"), descriptions.get(i), "0742", "****1234"))
                .toList();
        store.storePage(Source.CARD, customer, holder, Optional.empty(), "1:0", page, NOW, NOW.plus(LEASE));
        store.release(Source.CARD, customer, holder);
    }

    /** Outbox rows in id order: id, event id, transaction id, traceparent, published, attempts, parked. */
    private static List<OutboxRow> outbox() throws Exception {
        return DATABASE.asAdmin("""
                        select id || ',' || event_id || ',' || transaction_id || ',' || coalesce(traceparent, '')
                               || ',' || (published_at is not null) || ',' || attempts || ',' || (failed_at is not null)
                          from ingestion.outbox order by id""")
                .stream()
                .map(line -> line.split(",", -1))
                .map(parts -> new OutboxRow(Long.parseLong(parts[0]), parts[1], parts[2],
                        parts[3].isEmpty() ? null : parts[3], parts[4].equals("true"),
                        Integer.parseInt(parts[5]), parts[6].equals("true")))
                .toList();
    }

    private static long pending() throws Exception {
        return outbox().stream().filter(row -> !row.published()).count();
    }

    /** A gauge of the outbox backlog, as the service exports it. */
    private static double gauge(ConfigurableApplicationContext context, String name) {
        return context.getBean(MeterRegistry.class).get(name).gauge().value();
    }

    /** The relay's rows counted with {@code outcome}, as the service exports them. */
    private static double publishes(ConfigurableApplicationContext context, String outcome) {
        return context.getBean(MeterRegistry.class).get(MicrometerOutboxMetrics.PUBLISHES)
                .tag(MicrometerOutboxMetrics.OUTCOME_TAG, outcome).counter().count();
    }

    /** Waits for the backlog gauges to show {@code pending} and {@code parked} rows (each snapshot lives a second). */
    private static void awaitBacklog(ConfigurableApplicationContext context, int pending, int parked) {
        await().atMost(PATIENCE).untilAsserted(() -> {
            assertThat(gauge(context, MicrometerOutboxMetrics.PENDING)).as("pending gauge").isEqualTo(pending);
            assertThat(gauge(context, MicrometerOutboxMetrics.PARKED)).as("parked gauge").isEqualTo(parked);
        });
    }

    private record OutboxRow(
            long id, String eventId, String transactionId, String traceparent, boolean published,
            int attempts, boolean parked) {}

    /** Every record on the topic, from the beginning to the current end of each partition. */
    private static <V> List<ConsumerRecord<String, V>> topic(Deserializer<V> values) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        List<ConsumerRecord<String, V>> records = new ArrayList<>();
        try (KafkaConsumer<String, V> consumer = new KafkaConsumer<>(config, new StringDeserializer(), values)) {
            List<TopicPartition> partitions = consumer.partitionsFor(Topics.TRANSACTION_INGESTED).stream()
                    .map(info -> new TopicPartition(info.topic(), info.partition()))
                    .toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            Map<TopicPartition, Long> end = consumer.endOffsets(partitions);
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (partitions.stream().anyMatch(partition -> consumer.position(partition) < end.get(partition))) {
                assertThat(System.nanoTime()).as("topic read to its end in time").isLessThan(deadline);
                consumer.poll(Duration.ofMillis(500)).forEach(records::add);
            }
        }
        return records;
    }

    private static List<ConsumerRecord<String, TransactionIngested>> events() {
        AvroKafkaDeserializer<TransactionIngested> deserializer = new AvroKafkaDeserializer<>();
        deserializer.configure(Map.of(
                "apicurio.registry.url", registryUrl(),
                "apicurio.registry.use-specific-avro-reader", true), false);
        return topic(deserializer);
    }

    private static List<ConsumerRecord<String, TransactionIngested>> eventsWithIds(Collection<String> eventIds) {
        Set<String> wanted = Set.copyOf(eventIds);
        return events().stream().filter(event -> wanted.contains(event.value().getEventId())).toList();
    }

    private static String header(ConsumerRecord<?, ?> consumed, String name) {
        Header header = consumed.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.US_ASCII);
    }

    @Test
    void topicHasThreePartitionsAndEachEventIsKeyedTracedAndRegistered() throws Exception {
        try (ConfigurableApplicationContext context = start(false)) {
            OpenTelemetry openTelemetry = context.getBean(OpenTelemetry.class);
            Span span = openTelemetry.getTracer("outbox-relay-it").spanBuilder("ingest").startSpan();
            try (var _ = span.makeCurrent()) {
                storePage(context, 3);
            } finally {
                span.end();
            }

            assertThat(context.getBean(OutboxRelay.class).publishBatch()).isEqualTo(3);
        }

        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            TopicDescription description = admin.describeTopics(List.of(Topics.TRANSACTION_INGESTED))
                    .allTopicNames().get().get(Topics.TRANSACTION_INGESTED);
            assertThat(description.partitions()).hasSize(3);
        }

        List<OutboxRow> rows = outbox();
        assertThat(rows).hasSize(3).allMatch(OutboxRow::published);
        Map<String, OutboxRow> byEventId = rows.stream().collect(Collectors.toMap(OutboxRow::eventId, Function.identity()));
        List<ConsumerRecord<String, TransactionIngested>> events = eventsWithIds(byEventId.keySet());
        assertThat(events).hasSize(3);
        for (ConsumerRecord<String, TransactionIngested> event : events) {
            OutboxRow row = byEventId.get(event.value().getEventId());
            assertThat(event.key()).isEqualTo(customer.toString()).isLowerCase();
            assertThat(row.traceparent()).isNotNull();
            // The relay's publish span: in the stored trace, a span of its own (not the store span).
            String header = header(event, "traceparent");
            assertThat(header).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}");
            assertThat(header.substring(3, 35)).as("trace id").isEqualTo(row.traceparent().substring(3, 35));
            assertThat(header.substring(36, 52)).as("span id").isNotEqualTo(row.traceparent().substring(36, 52));
            assertThat(event.value().getOccurredAt()).isEqualTo(NOW);
            assertCarriesTheStoredTransaction(event.value().getTransaction(), row);
        }
        // Each row's own source transaction id, read back from the stored transaction it joins.
        Map<String, String> sourceTxnIdOf = DATABASE.asAdmin("""
                        select id || ',' || source_txn_id from ingestion.canonical_transaction
                         where customer_id = '%s'""".formatted(customer)).stream()
                .map(line -> line.split(",", 2))
                .collect(Collectors.toMap(parts -> parts[0], parts -> parts[1]));
        assertThat(events).allSatisfy(event -> assertThat(event.value().getTransaction().getSourceTxnId())
                .isEqualTo(sourceTxnIdOf.get(event.value().getTransaction().getTransactionId())));
        assertThat(events).extracting(event -> event.value().getTransaction().getSourceTxnId())
                .containsExactlyInAnyOrder(customer + "-0", customer + "-1", customer + "-2");

        // The schema id travels in the value (magic byte 0, then the id), not in headers.
        List<ConsumerRecord<String, byte[]>> raw = topic(new ByteArrayDeserializer()).stream()
                .filter(message -> customer.toString().equals(message.key()))
                .toList();
        assertThat(raw).hasSize(3).allSatisfy(message -> {
            assertThat(message.value()[0]).isZero();
            assertThat(StreamSupport.stream(message.headers().spliterator(), false).map(Header::key))
                    .containsExactly("traceparent");
        });

        HttpResponse<String> artifact = HTTP.send(
                HttpRequest.newBuilder(URI.create(registryUrl() + "/groups/default/artifacts/"
                                + Topics.TRANSACTION_INGESTED + "-value"))
                        .timeout(Duration.ofSeconds(10))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(artifact.statusCode()).as(artifact.body()).isEqualTo(200);
        assertThat(artifact.body()).contains("\"artifactType\":\"AVRO\"");
    }

    @Test
    void eachBatchPublishesAtMostBatchSizeRowsInIdOrder() throws Exception {
        try (ConfigurableApplicationContext context = start(false)) {
            storePage(context, 250);
            OutboxRelay relay = context.getBean(OutboxRelay.class);

            assertThat(relay.publishBatch()).isEqualTo(100);

            List<OutboxRow> rows = outbox();
            assertThat(rows).hasSize(250);
            assertThat(rows.subList(0, 100)).allMatch(OutboxRow::published);
            assertThat(rows.subList(100, 250)).noneMatch(OutboxRow::published);
            Map<String, Long> idOf = rows.stream().collect(Collectors.toMap(OutboxRow::eventId, OutboxRow::id));
            List<ConsumerRecord<String, TransactionIngested>> events = eventsWithIds(idOf.keySet());
            assertThat(events).extracting(event -> idOf.get(event.value().getEventId()))
                    .containsExactlyInAnyOrderElementsOf(outboxIds(1, 100));
            // One customer, one key, one partition: the records follow the outbox ids.
            assertThat(events).extracting(event -> idOf.get(event.value().getEventId())).isSorted();

            assertThat(relay.publishBatch()).isEqualTo(100);
            assertThat(relay.publishBatch()).isEqualTo(50);
            assertThat(relay.publishBatch()).isZero();
            assertThat(pending()).isZero();
            assertThat(eventsWithIds(idOf.keySet()).stream().map(event -> idOf.get(event.value().getEventId())))
                    .containsExactlyElementsOf(outboxIds(1, 250));
        }
    }

    /** Every field of the published transaction is the stored one (Story 1.5: the relay maps them all). */
    private void assertCarriesTheStoredTransaction(
            com.percyvalmasuku.txagg.contracts.events.CanonicalTransaction transaction, OutboxRow row) {
        assertThat(transaction.getTransactionId()).isEqualTo(row.transactionId());
        assertThat(transaction.getCustomerId()).isEqualTo(customer.toString());
        assertThat(transaction.getSource()).isEqualTo(com.percyvalmasuku.txagg.contracts.events.Source.CARD);
        assertThat(transaction.getAmount()).isEqualTo(new BigDecimal("12.3400"));
        assertThat(transaction.getCurrency()).isEqualTo("ZAR");
        assertThat(transaction.getDirection()).isEqualTo(com.percyvalmasuku.txagg.contracts.events.Direction.DEBIT);
        assertThat(transaction.getTransactedAt()).isEqualTo(Instant.parse("2026-11-15T22:30:00.123Z"));
        assertThat(transaction.getDescription()).isEqualTo(DESCRIPTION);
        assertThat(transaction.getMcc()).isEqualTo("0742");
        assertThat(transaction.getMaskedCardRef()).isEqualTo("****1234");
    }

    private static List<Long> outboxIds(long from, long to) {
        return LongStream.rangeClosed(from, to).boxed().toList();
    }

    @Test
    void pausedBrokerFailsTheRelayWithinTheSendTimeoutAndEveryRowIsPublishedOnceItReturns() throws Exception {
        try (ConfigurableApplicationContext context = start(false)) {
            OutboxRelay relay = context.getBean(OutboxRelay.class);
            storePage(context, 1);
            assertThat(relay.publishBatch()).as("producer connected before the pause").isEqualTo(1);

            String kafka = KAFKA.getContainerId();
            DockerClientFactory.instance().client().pauseContainerCmd(kafka).exec();
            double published = publishes(context, "published");
            try {
                emptyTheStore();
                storePage(context, 5);
                assertThat(pending()).as("ingestion succeeds with the broker paused").isEqualTo(5);
                awaitBacklog(context, 5, 0);
                assertThat(gauge(context, MicrometerOutboxMetrics.OLDEST_PENDING_AGE))
                        .as("age of the oldest pending row's event").isPositive();
                double failed = publishes(context, "failed");

                long started = System.nanoTime();
                assertThatThrownBy(relay::publishBatch).isInstanceOf(RuntimeException.class);
                assertThat(Duration.ofNanos(System.nanoTime() - started))
                        .isLessThan(SEND_TIMEOUT.plusSeconds(5));
                assertThat(pending()).as("rolled back, rows pending").isEqualTo(5);
                assertThat(outbox()).as("an outage is no row's fault").allMatch(row -> row.attempts() == 0);
                assertThat(publishes(context, "failed")).as("the rolled-back batch's rows").isEqualTo(failed + 5);
                assertThat(publishes(context, "published")).isEqualTo(published);
            } finally {
                DockerClientFactory.instance().client().unpauseContainerCmd(kafka).exec();
            }

            await().atMost(PATIENCE).pollInterval(Duration.ofSeconds(1)).untilAsserted(() -> {
                try {
                    relay.publishBatch();
                } catch (RuntimeException _) {
                    // The producer is still reconnecting; the next batch retries.
                }
                assertThat(pending()).isZero();
            });
            Set<String> eventIds = outbox().stream().map(OutboxRow::eventId).collect(Collectors.toSet());
            assertThat(eventsWithIds(eventIds).stream().map(event -> event.value().getEventId()).distinct())
                    .containsExactlyInAnyOrderElementsOf(eventIds);
            assertThat(publishes(context, "published")).as("published once the broker is back")
                    .isGreaterThanOrEqualTo(published + 5);
            awaitBacklog(context, 0, 0);
            assertThat(gauge(context, MicrometerOutboxMetrics.OLDEST_PENDING_AGE)).isZero();
        }
    }

    @Test
    void unreachableBrokerWithNoMetadataFailsTheBatchWithinTheSendTimeout() throws Exception {
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.put("txagg.kafka.bootstrap-servers", "localhost:9");
        properties.put("txagg.registry.url", registryUrl());
        properties.put("spring.kafka.admin.auto-create", false);
        properties.put("txagg.outbox.relay.enabled", false);
        properties.put("txagg.outbox.send-timeout", SEND_TIMEOUT.toSeconds() + "s");
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(IngestionServiceApplication.class)
                .web(WebApplicationType.NONE)
                .run(IngestionDatabase.arguments(properties))) {
            storePage(context, 3);

            long started = System.nanoTime();
            assertThatThrownBy(context.getBean(OutboxRelay.class)::publishBatch).isInstanceOf(RuntimeException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(SEND_TIMEOUT.plusSeconds(5));
            assertThat(pending()).as("rolled back, rows pending").isEqualTo(3);
        }
    }

    @Test
    void rowsStoredBeforeAStopArePublishedByTheScheduledRelayAfterARestartAndNothingElse() throws Exception {
        try (ConfigurableApplicationContext ignored = start(false)) {
            storePage(ignored, 4);
        }
        assertThat(pending()).as("stopped before the relay ran").isEqualTo(4);

        try (var _ = start(true)) {
            // No manual call: the scheduled relay publishes.
            await().atMost(PATIENCE).untilAsserted(() -> assertThat(pending()).isZero());
        }

        List<OutboxRow> rows = outbox();
        Set<String> stored = Set.copyOf(DATABASE.asAdmin(
                "select id::text from ingestion.canonical_transaction where customer_id = '" + customer + "'"));
        assertThat(stored).hasSize(4);
        List<ConsumerRecord<String, TransactionIngested>> customersEvents = events().stream()
                .filter(event -> customer.toString().equals(event.key()))
                .toList();
        assertThat(customersEvents).extracting(event -> event.value().getTransaction().getTransactionId())
                .as("every stored transaction is published, and no other")
                .containsExactlyInAnyOrderElementsOf(stored);
        assertThat(customersEvents).extracting(event -> event.value().getEventId())
                .containsExactlyInAnyOrderElementsOf(rows.stream().map(OutboxRow::eventId).toList());
        // Stored outside a unit, each page's store span is a root: the scheduled relay's records
        // still continue the trace stored on their row, not the relay batch's.
        Map<String, String> storedTrace = rows.stream()
                .collect(Collectors.toMap(OutboxRow::eventId, row -> row.traceparent().substring(3, 35)));
        assertThat(customersEvents).allSatisfy(event -> assertThat(header(event, "traceparent"))
                .contains("-" + storedTrace.get(event.value().getEventId()) + "-"));
    }

    @Test
    void aRowTheBrokerRefusesIsParkedAfterMaxAttemptsAndTheRowsBehindItArePublished() throws Exception {
        try (ConfigurableApplicationContext context = start(false, Map.of("txagg.outbox.max-attempts", 2))) {
            OutboxRelay relay = context.getBean(OutboxRelay.class);
            // Past the producer's max.request.size (1 MiB by default): the broker can never take it.
            storePage(context, List.of(DESCRIPTION, "x".repeat(2 * 1024 * 1024), DESCRIPTION));

            assertThatThrownBy(relay::publishBatch).isInstanceOf(RuntimeException.class);
            assertThat(outbox()).extracting(OutboxRow::attempts).containsExactly(0, 1, 0);
            assertThat(outbox()).noneMatch(OutboxRow::parked);

            assertThatThrownBy(relay::publishBatch).isInstanceOf(RuntimeException.class);
            assertThat(outbox()).extracting(OutboxRow::parked).containsExactly(false, true, false);
            awaitBacklog(context, 2, 1);

            assertThat(relay.publishBatch()).as("the rows behind the parked one").isEqualTo(2);
            assertThat(relay.publishBatch()).isZero();
            List<OutboxRow> rows = outbox();
            assertThat(rows).extracting(OutboxRow::published).containsExactly(true, false, true);
            assertThat(rows.get(1).attempts()).isEqualTo(2);
            assertThat(eventsWithIds(List.of(rows.get(1).eventId()))).as("never sent").isEmpty();
        }
    }

    @Test
    void acknowledgedEventsWhoseRowsCannotBeMarkedAreSentAgainWithTheSameEventIds() throws Exception {
        try (ConfigurableApplicationContext context = start(false)) {
            OutboxRelay relay = context.getBean(OutboxRelay.class);
            storePage(context, 3);
            List<String> eventIds = outbox().stream().map(OutboxRow::eventId).toList();

            try (var _ = FailingOutboxMark.on(DATABASE)) {
                assertThatThrownBy(relay::publishBatch).isInstanceOf(RuntimeException.class);
            }
            assertThat(pending()).as("rows stay pending").isEqualTo(3);
            assertThat(eventsWithIds(eventIds)).as("already acknowledged").hasSize(3);

            assertThat(relay.publishBatch()).isEqualTo(3);

            assertThat(pending()).isZero();
            Map<String, Long> sends = eventsWithIds(eventIds).stream()
                    .collect(Collectors.groupingBy(event -> event.value().getEventId(), Collectors.counting()));
            assertThat(sends).containsOnlyKeys(eventIds).allSatisfy((eventId, count) -> assertThat(count).isEqualTo(2));
        }
    }
}
