package com.percyvalmasuku.txagg.categoriser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.contracts.events.CanonicalTransaction;
import com.percyvalmasuku.txagg.contracts.events.Direction;
import com.percyvalmasuku.txagg.contracts.events.Source;
import com.percyvalmasuku.txagg.contracts.events.TransactionCategorised;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import io.apicurio.registry.serde.avro.AvroKafkaDeserializer;
import io.apicurio.registry.serde.avro.AvroKafkaSerializer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.DecoderFactory;
import org.apache.avro.io.EncoderFactory;
import org.apache.avro.specific.SpecificDatumWriter;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.Deserializer;
import org.apache.kafka.common.serialization.Serializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Story 3.3 end to end on the compose images (PostgreSQL with the init script, Kafka without topic
 * auto-creation, Apicurio Registry with the global {@code BACKWARD} rule): the test plays
 * ingestion-service, publishing {@code TransactionIngested} events, and reads what the categoriser
 * publishes. The service starts before the ingested topic exists; the tests run in order on it.
 */
@ExtendWith(OutputCaptureExtension.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class CategorisedEventIT {

    private static final Duration PATIENCE = Duration.ofSeconds(90);
    /** Long enough for several retries of the held record. */
    private static final Duration OUTAGE = Duration.ofSeconds(12);
    private static final int PARTITIONS = 3;
    private static final String DLT = "txagg.transaction.ingested.v1.txagg.categoriser.dlt";
    private static final String GROUP = "txagg.categoriser";
    private static final String RENT = "Mzansi Property | Monthly RENT";

    private static final CategoriserDatabase DATABASE = CategoriserDatabase.start();
    private static final KafkaContainer KAFKA = new KafkaContainer(ComposeFile.image("kafka"))
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");
    private static final GenericContainer<?> REGISTRY = new GenericContainer<>(ComposeFile.image("registry"))
            .withEnv("APICURIO_RULES_GLOBAL_COMPATIBILITY", "BACKWARD")
            .withExposedPorts(8080, 9000)
            .waitingFor(Wait.forHttp("/health/ready").forPort(9000).forStatusCode(200)
                    .withStartupTimeout(Duration.ofMinutes(2)));
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private static ConfigurableApplicationContext service;
    private static KafkaProducer<String, Object> avro;
    private static KafkaProducer<String, byte[]> raw;

    private final UUID customer = UUID.randomUUID();

    @BeforeAll
    static void startTheServiceBeforeTheIngestedTopicExists() {
        KAFKA.start();
        REGISTRY.start();
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.put("txagg.kafka.bootstrap-servers", KAFKA.getBootstrapServers());
        properties.put("txagg.registry.url", registryUrl());
        properties.put("txagg.kafka.send-timeout", "5s");
        properties.put("server.port", 0);
        service = new SpringApplicationBuilder(CategoriserServiceApplication.class, CapturedSpans.class)
                .run(properties.entrySet().stream().map(p -> "--" + p.getKey() + "=" + p.getValue()).toArray(String[]::new));
        AvroKafkaSerializer<Object> values = new AvroKafkaSerializer<>();
        values.configure(registryConfig(Map.of("apicurio.registry.auto-register", true)), false);
        avro = producer(values);
        raw = producer(new ByteArraySerializer());
    }

    @AfterAll
    static void stopTheService() {
        for (AutoCloseable closeable : new AutoCloseable[] {avro, raw, service}) {
            try {
                if (closeable != null) {
                    closeable.close();
                }
            } catch (Exception _) {
                // Closing after the tests; nothing to assert.
            }
        }
    }

    @Test
    @Order(1)
    void staysLiveWithoutTheIngestedTopicDeclaresItsOwnTopicsAndConsumesOnceTheTopicExists() throws Exception {
        try (Admin admin = admin()) {
            assertThat(admin.listTopics().names().get()).doesNotContain(Topics.TRANSACTION_INGESTED)
                    .contains(Topics.TRANSACTION_CATEGORISED, DLT);
            Map<String, TopicDescription> declared =
                    admin.describeTopics(List.of(Topics.TRANSACTION_CATEGORISED, DLT)).allTopicNames().get();
            assertThat(declared.values()).hasSize(2).allSatisfy(topic -> assertThat(topic.partitions()).hasSize(PARTITIONS));
        }
        URI liveness = URI.create("http://localhost:" + service.getEnvironment().getProperty("local.server.port")
                + "/actuator/health/liveness");
        List<Integer> statuses = new CopyOnWriteArrayList<>();
        ScheduledExecutorService probe = Executors.newSingleThreadScheduledExecutor();
        try {
            probe.scheduleWithFixedDelay(() -> statuses.add(status(liveness)), 0, 500, TimeUnit.MILLISECONDS);
            await().during(Duration.ofSeconds(10)).atMost(PATIENCE)
                    .until(() -> statuses.stream().allMatch(code -> code == 200));

            try (Admin admin = admin()) {
                admin.createTopics(List.of(new NewTopic(Topics.TRANSACTION_INGESTED, PARTITIONS, (short) 1)))
                        .all().get();
            }
            TransactionIngested event = ingested("4814", "Lekker Telecoms");
            send(avro, event);

            assertThat(awaitCategorised(event).getCategoryCode()).isEqualTo("TELECOMS_AND_INTERNET");
        } finally {
            // shutdown, not shutdownNow: interrupting a probe in flight would record -1 for a service
            // that was live. The probe's own request timeout bounds the wait.
            probe.shutdown();
            probe.awaitTermination(10, TimeUnit.SECONDS);
        }
        assertThat(statuses).as("liveness polled throughout").hasSizeGreaterThan(20).containsOnly(200);
    }

    @Test
    @Order(2)
    void eachIngestedEventGetsOneCategorisedEventKeyedByTheCustomerWithTheTransactionUnmodified() throws Exception {
        TransactionIngested mapped = ingested("4814", "Lekker Telecoms");
        TransactionIngested keyword = ingested(null, RENT);
        TransactionIngested nothing = ingested(null, "Synthetic purchase");
        for (TransactionIngested event : List.of(mapped, keyword, nothing)) {
            send(avro, event);
        }

        List<List<Object>> results = new ArrayList<>();
        for (TransactionIngested event : List.of(mapped, keyword, nothing)) {
            ConsumerRecord<String, TransactionCategorised> published = awaitCategorisedRecord(event);
            assertThat(published.key()).isEqualTo(customer.toString());
            assertThat(published.value().getTransaction()).isEqualTo(event.getTransaction());
            results.add(List.of(published.value().getCategoryCode(), published.value().getStrategyId(),
                    published.value().getRulesetVersion()));
        }
        assertThat(results).containsExactly(
                List.of("TELECOMS_AND_INTERNET", "MCC", 1),
                List.of("RENT_AND_PREMISES", "KEYWORD", 1),
                List.of("UNCATEGORISED", "FALLBACK", 1));

        HttpResponse<String> artifact = HTTP.send(HttpRequest.newBuilder(URI.create(registryUrl()
                        + "/groups/default/artifacts/" + Topics.TRANSACTION_CATEGORISED + "-value")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(artifact.statusCode()).as(artifact.body()).isEqualTo(200);
    }

    @Test
    @Order(3)
    void aRedeliveredEventIsCategorisedTheSameWay() throws Exception {
        TransactionIngested event = ingested(null, RENT);
        send(avro, event);
        send(avro, event);

        await().atMost(PATIENCE).until(() -> categorised(event).size() == 2);
        List<TransactionCategorised> twice = categorised(event).stream().map(ConsumerRecord::value).toList();
        assertThat(twice).extracting(
                        TransactionCategorised::getEventId, TransactionCategorised::getCategoryCode,
                        TransactionCategorised::getStrategyId, TransactionCategorised::getRulesetVersion)
                .containsOnly(tuple(
                        twice.getFirst().getEventId(), "RENT_AND_PREMISES", "KEYWORD", 1));
    }

    @Test
    @Order(4)
    void undeserialisableAndInvalidRecordsAreDeadLetteredAndConsumptionContinues(CapturedOutput output)
            throws Exception {
        byte[] garbage = "not an Avro value from the registry".getBytes(StandardCharsets.UTF_8);
        TransactionIngested badCustomer = ingested(null, RENT);
        badCustomer.getTransaction().setCustomerId("NOT-A-UUID");
        List<RecordMetadata> poison = List.of(send(raw, customer.toString(), garbage), send(avro, customer.toString(), badCustomer),
                send(raw, customer.toString(), null));
        TransactionIngested valid = ingested(null, RENT);
        send(avro, valid);

        awaitCategorised(valid);
        await().atMost(PATIENCE).until(() -> deadLetters().size() == poison.size());
        List<ConsumerRecord<String, byte[]>> deadLetters = deadLetters();
        assertThat(deadLetters).allSatisfy(dead -> {
            assertThat(dead.partition()).isEqualTo(poison.getFirst().partition());
            assertThat(new String(dead.headers().lastHeader("kafka_dlt-original-topic").value(), StandardCharsets.UTF_8))
                    .isEqualTo(Topics.TRANSACTION_INGESTED);
        });
        assertThat(deadLetters.getFirst().value()).isEqualTo(garbage);
        assertThat(deadLetters.get(1).value()).isNotNull();
        assertThat(deadLetters.getLast().value()).isNull();
        // NFR5: neither the dead-letter lines nor the categorised lines carry the description.
        assertThat(output.getAll()).contains("Ingested record dead-lettered", "TransactionCategorised published")
                .doesNotContain("Mzansi", "Lekker", "Synthetic purchase");
    }

    @Test
    @Order(5)
    void aPausedDatabaseDoesNotStopCategorisation() throws Exception {
        String postgres = DATABASE.container().getContainerId();
        DockerClientFactory.instance().client().pauseContainerCmd(postgres).exec();
        try {
            TransactionIngested event = ingested("4814", "Lekker Telecoms");
            send(avro, event);

            assertThat(awaitCategorised(event).getCategoryCode()).isEqualTo("TELECOMS_AND_INTERNET");
        } finally {
            DockerClientFactory.instance().client().unpauseContainerCmd(postgres).exec();
        }
        assertThat(deadLetters()).isEmpty();
    }

    /**
     * Written with a schema the service has never resolved, so reading it needs the registry. A
     * paused registry accepts the connection and never answers, so the record is held inside the
     * poll; the classification of registry failures as retryable is covered by {@code PoisonRecordsTest}.
     */
    @Test
    @Order(6)
    void anEventIsHeldWhileTheRegistryIsPausedAndCategorisedOnceItReturns() throws Exception {
        TransactionIngested event = ingested(null, RENT);
        byte[] framed;
        try (AvroKafkaSerializer<GenericRecord> serializer = new AvroKafkaSerializer<>()) {
            String artifact = "categorised-event-it-" + UUID.randomUUID();
            serializer.configure(registryConfig(Map.of(
                    "apicurio.registry.auto-register", true,
                    "apicurio.registry.artifact.artifact-id", artifact)), false);
            framed = serializer.serialize(Topics.TRANSACTION_INGESTED, asVariant(event, artifact));
        }

        String registry = REGISTRY.getContainerId();
        DockerClientFactory.instance().client().pauseContainerCmd(registry).exec();
        try {
            assertHeld(send(raw, customer.toString(), framed));
        } finally {
            DockerClientFactory.instance().client().unpauseContainerCmd(registry).exec();
        }

        assertThat(awaitCategorised(event).getCategoryCode()).isEqualTo("RENT_AND_PREMISES");
        assertThat(deadLetters()).isEmpty();
    }

    /** Last: the categorised topic is deleted, so no produce is acknowledged until it is back. */
    @Test
    @Order(7)
    void anUnacknowledgedProduceLeavesTheOffsetUncommittedAndTheEventIsProcessedAgain(CapturedOutput output)
            throws Exception {
        try (Admin admin = admin()) {
            admin.deleteTopics(List.of(Topics.TRANSACTION_CATEGORISED)).all().get();
            await().atMost(PATIENCE).until(() -> !admin.listTopics().names().get().contains(Topics.TRANSACTION_CATEGORISED));
        }
        TransactionIngested event = ingested("4814", "Lekker Telecoms");
        RecordMetadata held = send(avro, event);

        assertHeld(held);

        try (Admin admin = admin()) {
            admin.createTopics(List.of(new NewTopic(Topics.TRANSACTION_CATEGORISED, PARTITIONS, (short) 1)))
                    .all().get();
        }
        assertThat(awaitCategorised(event).getCategoryCode()).isEqualTo("TELECOMS_AND_INTERNET");
        TopicPartition partition = new TopicPartition(Topics.TRANSACTION_INGESTED, held.partition());
        await().atMost(PATIENCE).untilAsserted(() ->
                assertThat(committedOffsets().get(partition).offset()).isGreaterThan(held.offset()));
        assertThat(deadLetters()).isEmpty();
        // The failed sends were logged without the event, which holds the description (NFR5).
        assertThat(output.getAll()).contains("Exception thrown when sending a message").doesNotContain("Lekker");
    }

    /**
     * A record whose {@code traceparent} names an upstream span (the outbox relay's) is consumed in
     * that trace: the consume span is its child, tagged with the transaction and event ids only, and
     * the categorised record carries the trace on through the observed produce.
     */
    @Test
    @Order(8)
    void aConsumedRecordContinuesTheTraceOfItsTraceparentIntoTheCategorisedRecord() throws Exception {
        String traceId = UUID.randomUUID().toString().replace("-", "");
        String relaySpanId = traceId.substring(0, 16);
        TransactionIngested event = ingested("4814", "Lekker Telecoms");
        ProducerRecord<String, Object> traced = new ProducerRecord<>(
                Topics.TRANSACTION_INGESTED, event.getTransaction().getCustomerId(), event);
        traced.headers().add("traceparent",
                ("00-" + traceId + "-" + relaySpanId + "-01").getBytes(StandardCharsets.US_ASCII));
        avro.send(traced).get();

        ConsumerRecord<String, TransactionCategorised> published = awaitCategorisedRecord(event);
        Header header = published.headers().lastHeader("traceparent");
        assertThat(header).as("traceparent of the categorised record").isNotNull();
        assertThat(new String(header.value(), StandardCharsets.US_ASCII)).startsWith("00-" + traceId + "-");

        // Spans are captured as they end: the producer's can end before the consume that sent it.
        await().atMost(PATIENCE).until(() -> CapturedSpans.ofTrace(traceId).stream()
                .map(SpanData::getKind).collect(Collectors.toSet())
                .containsAll(Set.of(SpanKind.PRODUCER, SpanKind.CONSUMER)));
        List<SpanData> spans = CapturedSpans.ofTrace(traceId);
        SpanData consume = spans.stream().filter(span -> span.getKind() == SpanKind.CONSUMER).findFirst().orElseThrow();
        assertThat(consume.getParentSpanId()).as("the consume span's parent").isEqualTo(relaySpanId);
        assertThat(consume.getAttributes().get(AttributeKey.stringKey("transactionId")))
                .isEqualTo(event.getTransaction().getTransactionId());
        assertThat(consume.getAttributes().get(AttributeKey.stringKey("eventId"))).isEqualTo(event.getEventId());
        assertThat(spans).as("no span of the trace carries the description")
                .allSatisfy(span -> assertThat(span.getAttributes().asMap().values())
                        .extracting(String::valueOf).noneMatch(value -> value.contains("Lekker")));
    }

    /** For a while: the record's offset is not committed and nothing is dead-lettered. */
    private void assertHeld(RecordMetadata held) {
        TopicPartition partition = new TopicPartition(Topics.TRANSACTION_INGESTED, held.partition());
        await().during(OUTAGE).atMost(OUTAGE.plus(PATIENCE)).untilAsserted(() -> {
            OffsetAndMetadata committed = committedOffsets().get(partition);
            assertThat(committed == null ? 0 : committed.offset()).as("offset not committed past the held record")
                    .isLessThanOrEqualTo(held.offset());
            assertThat(deadLetters()).as("nothing dead-lettered").isEmpty();
        });
    }

    private TransactionIngested ingested(String mcc, String description) {
        return TransactionIngested.newBuilder()
                .setEventId(UUID.randomUUID().toString())
                .setOccurredAt(Instant.parse("2026-11-20T08:00:00Z"))
                .setTransaction(CanonicalTransaction.newBuilder()
                        .setTransactionId(UUID.randomUUID().toString())
                        .setCustomerId(customer.toString())
                        .setSource(mcc == null ? Source.EFT : Source.CARD)
                        .setSourceTxnId("IT-" + UUID.randomUUID())
                        .setAmount(new BigDecimal("12.3400"))
                        .setCurrency("ZAR")
                        .setDirection(Direction.DEBIT)
                        .setTransactedAt(Instant.parse("2026-11-19T15:30:00Z"))
                        .setDescription(description)
                        .setMcc(mcc)
                        .setMaskedCardRef(mcc == null ? null : "****9876")
                        .build())
                .build();
    }

    private static RecordMetadata send(KafkaProducer<String, Object> producer, TransactionIngested event)
            throws Exception {
        return producer.send(new ProducerRecord<>(
                Topics.TRANSACTION_INGESTED, event.getTransaction().getCustomerId(), event)).get();
    }

    private static <V> RecordMetadata send(KafkaProducer<String, V> producer, String key, V value)
            throws Exception {
        return producer.send(new ProducerRecord<>(Topics.TRANSACTION_INGESTED, key, value)).get();
    }

    private TransactionCategorised awaitCategorised(TransactionIngested event) {
        return awaitCategorisedRecord(event).value();
    }

    private ConsumerRecord<String, TransactionCategorised> awaitCategorisedRecord(TransactionIngested event) {
        await().atMost(PATIENCE).pollInterval(Duration.ofMillis(500)).until(() -> !categorised(event).isEmpty());
        return categorised(event).getFirst();
    }

    /** The categorised events of one ingested event's transaction. */
    private static List<ConsumerRecord<String, TransactionCategorised>> categorised(TransactionIngested event) {
        AvroKafkaDeserializer<TransactionCategorised> values = new AvroKafkaDeserializer<>();
        values.configure(registryConfig(Map.of("apicurio.registry.use-specific-avro-reader", true)), false);
        String transaction = event.getTransaction().getTransactionId();
        return readAll(Topics.TRANSACTION_CATEGORISED, values).stream()
                .filter(published -> published.value().getTransaction().getTransactionId().equals(transaction))
                .toList();
    }

    private List<ConsumerRecord<String, byte[]>> deadLetters() {
        return readAll(DLT, new ByteArrayDeserializer()).stream()
                .filter(dead -> customer.toString().equals(dead.key()))
                .toList();
    }

    /** Every record of the topic, from the start of each partition to its current end. */
    private static <V> List<ConsumerRecord<String, V>> readAll(String topic, Deserializer<V> values) {
        List<ConsumerRecord<String, V>> records = new ArrayList<>();
        try (KafkaConsumer<String, V> consumer = new KafkaConsumer<>(
                Map.of(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()),
                new StringDeserializer(), values)) {
            List<TopicPartition> partitions = consumer.partitionsFor(topic).stream()
                    .map(info -> new TopicPartition(topic, info.partition()))
                    .toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            Map<TopicPartition, Long> ends = consumer.endOffsets(partitions);
            Instant giveUp = Instant.now().plusSeconds(30);
            while (partitions.stream().anyMatch(p -> consumer.position(p) < ends.get(p)) && Instant.now().isBefore(giveUp)) {
                consumer.poll(Duration.ofMillis(200)).forEach(records::add);
            }
        }
        return records;
    }

    private static Map<TopicPartition, OffsetAndMetadata> committedOffsets() throws Exception {
        try (Admin admin = admin()) {
            return admin.listConsumerGroupOffsets(GROUP).partitionsToOffsetAndMetadata().get();
        }
    }

    /** The event as a generic record of its schema with another document: a new schema id, same fields. */
    private static GenericRecord asVariant(TransactionIngested event, String marker) throws Exception {
        String schema = TransactionIngested.getClassSchema().toString();
        Schema variant = new Schema.Parser().parse(schema.replaceFirst("\"doc\":\"", "\"doc\":\"" + marker + ". "));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryEncoder encoder = EncoderFactory.get().binaryEncoder(bytes, null);
        new SpecificDatumWriter<>(TransactionIngested.class).write(event, encoder);
        encoder.flush();
        return new GenericDatumReader<GenericRecord>(TransactionIngested.getClassSchema(), variant)
                .read(null, DecoderFactory.get().binaryDecoder(bytes.toByteArray(), null));
    }

    private static <V> KafkaProducer<String, V> producer(Serializer<V> values) {
        return new KafkaProducer<>(
                Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(), ProducerConfig.ACKS_CONFIG, "all"),
                new StringSerializer(), values);
    }

    private static Admin admin() {
        return Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()));
    }

    private static String registryUrl() {
        return "http://" + REGISTRY.getHost() + ":" + REGISTRY.getMappedPort(8080) + "/apis/registry/v3";
    }

    private static Map<String, Object> registryConfig(Map<String, Object> extra) {
        Map<String, Object> config = new HashMap<>(extra);
        config.put("apicurio.registry.url", registryUrl());
        config.put("apicurio.registry.headers.enabled", false);
        return config;
    }

    private static int status(URI uri) {
        try {
            return HTTP.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).GET().build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            return -1;
        } catch (Exception _) {
            return -1;
        }
    }
}
