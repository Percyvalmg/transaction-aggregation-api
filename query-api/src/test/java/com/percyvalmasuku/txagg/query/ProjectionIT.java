package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import io.apicurio.registry.serde.avro.AvroKafkaSerializer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.DecoderFactory;
import org.apache.avro.io.EncoderFactory;
import org.apache.avro.specific.SpecificDatumWriter;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The projection of Story 1.6 on PostgreSQL, Kafka and Apicurio Registry, all on the compose images:
 * the test publishes {@code TransactionIngested} events itself, as ingestion-service would, and
 * watches the read model and the dead-letter topic.
 */
@ExtendWith(OutputCaptureExtension.class)
class ProjectionIT {

    private static final Duration PATIENCE = Duration.ofSeconds(60);
    /** Long enough for several retries of a failing record, short enough for a test. */
    private static final Duration OUTAGE = Duration.ofSeconds(12);
    private static final String DLT = Topics.TRANSACTION_INGESTED + ".txagg.query.dlt";

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();
    private static final KafkaContainer KAFKA = Messaging.kafka();
    private static final GenericContainer<?> REGISTRY = Messaging.registry();

    private static ConfigurableApplicationContext context;
    private static KafkaProducer<String, Object> avro;
    private static KafkaProducer<String, byte[]> raw;

    private final UUID customer = UUID.randomUUID();

    @BeforeAll
    static void start() throws Exception {
        Messaging.createIngestedTopic(KAFKA);
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.put("txagg.kafka.bootstrap-servers", KAFKA.getBootstrapServers());
        properties.put("txagg.registry.url", Messaging.registryUrl(REGISTRY));
        context = new SpringApplicationBuilder(QueryApiApplication.class)
                .web(WebApplicationType.NONE)
                .run(QueryDatabase.arguments(properties));
        avro = Messaging.avroProducer(KAFKA, REGISTRY);
        raw = Messaging.rawProducer(KAFKA);
    }

    @AfterAll
    static void stop() {
        if (avro != null) {
            avro.close();
        }
        if (raw != null) {
            raw.close();
        }
        if (context != null) {
            context.close();
        }
    }

    /** The read model's row as JSON, with its row version: equal text and xmin mean no write at all. */
    private static String rowSnapshot(UUID transaction) throws Exception {
        List<String> rows = DATABASE.asAdmin("select xmin::text || ' ' || row_to_json(r)::text"
                + " from query.read_transaction r where transaction_id = '" + transaction + "'");
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static JsonNode row(UUID transaction) throws Exception {
        List<String> rows = DATABASE.asAdmin("select row_to_json(r)::text from query.read_transaction r"
                + " where transaction_id = '" + transaction + "'");
        return rows.isEmpty() ? null : JsonMapper.shared().readTree(rows.getFirst());
    }

    private static long rowCount(UUID transaction) throws Exception {
        return Long.parseLong(DATABASE.asAdmin(
                "select count(*) from query.read_transaction where transaction_id = '" + transaction + "'").getFirst());
    }

    private static void awaitRow(UUID transaction) {
        await().atMost(PATIENCE).pollInterval(Duration.ofMillis(250))
                .untilAsserted(() -> assertThat(rowCount(transaction)).isOne());
    }

    private List<ConsumerRecord<String, byte[]>> deadLetters() {
        return Messaging.records(KAFKA, DLT).stream().filter(deadLetter -> customer.toString().equals(deadLetter.key())).toList();
    }

    private static String header(ConsumerRecord<?, ?> consumed, String name) {
        Header header = consumed.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    /** The recoverer writes the source offset as a big-endian long. */
    private static long originalOffset(ConsumerRecord<?, ?> consumed) {
        return ByteBuffer.wrap(consumed.headers().lastHeader("kafka_dlt-original-offset").value()).getLong();
    }

    /** The exception class names the dead-letter recoverer records on a dead letter. */
    private static String exceptions(ConsumerRecord<?, ?> consumed) {
        return header(consumed, "kafka_dlt-exception-fqcn") + " " + header(consumed, "kafka_dlt-exception-cause-fqcn");
    }

    private static UUID demoCustomer() throws IOException {
        try (InputStream in = ProjectionIT.class.getClassLoader().getResourceAsStream("fixtures/demo-customers.json")) {
            assertThat(in).as("demo customer fixture from contracts").isNotNull();
            return UUID.fromString(JsonMapper.shared().readTree(in).get("customers").get(0).get("customerId").asString());
        }
    }

    @Test
    void eachIngestedTransactionOfADemoCustomerAppearsOncePendingWithItsSourceAmount(CapturedOutput output)
            throws Exception {
        UUID demo = demoCustomer();
        Map<UUID, BigDecimal> amounts = new LinkedHashMap<>();
        for (String amount : List.of("0.0001", "12.3400", "1234.5678", "999999999999999.9999", "50.0000")) {
            amounts.put(UUID.randomUUID(), new BigDecimal(amount));
        }
        Instant lateEvening = Instant.parse("2026-11-16T23:30:00Z");
        for (Map.Entry<UUID, BigDecimal> entry : amounts.entrySet()) {
            Messaging.send(avro, demo.toString(), Messaging.event(demo, entry.getKey(), entry.getValue(), lateEvening));
        }

        amounts.keySet().forEach(ProjectionIT::awaitRow);

        for (Map.Entry<UUID, BigDecimal> entry : amounts.entrySet()) {
            JsonNode row = row(entry.getKey());
            assertThat(rowCount(entry.getKey())).isOne();
            assertThat(row.get("customer_id").asString()).isEqualTo(demo.toString());
            assertThat(row.get("categorisation_status").asString()).isEqualTo("PENDING");
            assertThat(row.get("category_code").isNull()).isTrue();
            assertThat(row.get("ruleset_version").isNull()).isTrue();
            // 23:30 UTC is 01:30 the next morning in Johannesburg.
            assertThat(row.get("business_date").asString()).isEqualTo("2026-11-17");
        }
        // Read as text, not through a JSON number: equal to the source amounts to four decimal places.
        Map<UUID, BigDecimal> stored = DATABASE.asAdmin("select transaction_id || '=' || amount::text"
                        + " from query.read_transaction where transaction_id in ("
                        + amounts.keySet().stream().map(id -> "'" + id + "'").collect(Collectors.joining(",")) + ")")
                .stream()
                .map(line -> line.split("="))
                .collect(Collectors.toMap(parts -> UUID.fromString(parts[0]), parts -> new BigDecimal(parts[1])));
        assertThat(stored).isEqualTo(amounts);

        // NFR5: the projection logs ids, never the description, amount or card reference.
        assertThat(output.getAll()).contains(amounts.keySet().iterator().next().toString())
                .doesNotContain("Synthetic purchase", "****1234", "1234.5678", "999999999999999.9999");
    }

    @Test
    void redeliveryLeavesTheRowByteForByteUnchanged() throws Exception {
        UUID transaction = UUID.randomUUID();
        TransactionIngested first = Messaging.event(
                customer, transaction, new BigDecimal("12.3400"), Instant.parse("2026-11-16T10:00:00Z"));
        Messaging.send(avro, customer.toString(), first);
        awaitRow(transaction);
        String before = rowSnapshot(transaction);

        // The same event again, and one for the same transaction with another event id and other values.
        Messaging.send(avro, customer.toString(), first);
        TransactionIngested other = Messaging.event(
                customer, transaction, new BigDecimal("99.0000"), Instant.parse("2026-11-01T10:00:00Z"));
        Messaging.send(avro, customer.toString(), other);
        // Same key, same partition: once the marker is applied, so are the two before it.
        UUID marker = UUID.randomUUID();
        Messaging.send(avro, customer.toString(),
                Messaging.event(customer, marker, BigDecimal.ONE.setScale(4), Instant.parse("2026-11-16T10:00:00Z")));
        awaitRow(marker);

        assertThat(rowCount(transaction)).isOne();
        assertThat(rowSnapshot(transaction)).isEqualTo(before);
        assertThat(deadLetters()).isEmpty();
    }

    @Test
    void undeserialisableAndInvalidRecordsAreDeadLetteredAndConsumptionContinues(CapturedOutput output)
            throws Exception {
        String key = customer.toString();
        byte[] garbage = "not an Apicurio-framed Avro value".getBytes(StandardCharsets.UTF_8);
        List<RecordMetadata> sent = new ArrayList<>();
        sent.add(Messaging.send(raw, key, garbage));
        sent.add(Messaging.send(avro, key, Messaging.event(
                customer, UUID.randomUUID(), new BigDecimal("0.0000"), Instant.parse("2026-11-16T10:00:00Z"))));
        TransactionIngested badUuid = Messaging.event(
                customer, UUID.randomUUID(), BigDecimal.TEN.setScale(4), Instant.parse("2026-11-16T10:00:00Z"));
        badUuid.getTransaction().setTransactionId("not-a-uuid");
        sent.add(Messaging.send(avro, key, badUuid));
        TransactionIngested badCurrency = Messaging.event(
                customer, UUID.randomUUID(), BigDecimal.TEN.setScale(4), Instant.parse("2026-11-16T10:00:00Z"));
        badCurrency.getTransaction().setCurrency("RAND");
        sent.add(Messaging.send(avro, key, badCurrency));
        // Values the database would refuse: dead-lettered, not retried forever.
        TransactionIngested nulDescription = Messaging.event(
                customer, UUID.randomUUID(), BigDecimal.TEN.setScale(4), Instant.parse("2026-11-16T10:00:00Z"));
        nulDescription.getTransaction().setDescription("Synthetic\u0000purchase");
        sent.add(Messaging.send(avro, key, nulDescription));
        sent.add(Messaging.send(avro, key, Messaging.event(
                customer, UUID.randomUUID(), BigDecimal.TEN.setScale(4), Instant.parse("+300000-01-01T00:00:00Z"))));
        sent.add(Messaging.send(raw, key, null));
        UUID valid = UUID.randomUUID();
        Messaging.send(avro, key,
                Messaging.event(customer, valid, new BigDecimal("7.0000"), Instant.parse("2026-11-16T10:00:00Z")));

        awaitRow(valid);

        try (var admin = Messaging.admin(KAFKA)) {
            TopicDescription description = admin.describeTopics(List.of(DLT)).allTopicNames().get().get(DLT);
            assertThat(description.partitions()).hasSize(Messaging.PARTITIONS);
        }
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(deadLetters()).hasSize(sent.size()));
        List<ConsumerRecord<String, byte[]>> deadLetters = deadLetters();
        int partition = sent.getFirst().partition();
        assertThat(deadLetters).allSatisfy(dead -> {
            assertThat(dead.partition()).as("same partition as the source record").isEqualTo(partition);
            assertThat(header(dead, "kafka_dlt-original-topic")).isEqualTo(Topics.TRANSACTION_INGESTED);
        });
        assertThat(deadLetters).extracting(ProjectionIT::originalOffset)
                .containsExactlyElementsOf(sent.stream().map(RecordMetadata::offset).toList());
        assertThat(deadLetters.getFirst().value()).as("original bytes").isEqualTo(garbage);
        assertThat(exceptions(deadLetters.getFirst())).contains("DeserializationException");
        assertThat(deadLetters.subList(1, deadLetters.size()))
                .allSatisfy(dead -> assertThat(exceptions(dead)).contains("InvalidEventException"));
        assertThat(deadLetters.getLast().value()).as("a record with no value stays without one").isNull();

        // NFR5: dead-letter lines name the reason and the record's place, never the value.
        assertThat(output.getAll()).contains("Record sent to the dead-letter topic")
                .doesNotContain("Synthetic purchase", "****1234", "RAND");
    }

    @Test
    void eventsConsumedWhileTheDatabaseIsPausedAreRetriedAndAppliedOnceItReturns() throws Exception {
        UUID one = UUID.randomUUID();
        UUID two = UUID.randomUUID();
        String postgres = DATABASE.container().getContainerId();
        DockerClientFactory.instance().client().pauseContainerCmd(postgres).exec();
        try {
            Messaging.send(avro, customer.toString(),
                    Messaging.event(customer, one, new BigDecimal("1.0000"), Instant.parse("2026-11-16T10:00:00Z")));
            Messaging.send(avro, customer.toString(),
                    Messaging.event(customer, two, new BigDecimal("2.0000"), Instant.parse("2026-11-16T10:00:00Z")));
            await().during(OUTAGE).atMost(OUTAGE.plus(PATIENCE)).pollInterval(Duration.ofMillis(500))
                    .untilAsserted(() -> assertThat(deadLetters())
                            .as("nothing dead-lettered while the database is down").isEmpty());
        } finally {
            DockerClientFactory.instance().client().unpauseContainerCmd(postgres).exec();
        }

        awaitRow(one);
        awaitRow(two);
        assertThat(deadLetters()).isEmpty();
    }

    /**
     * The event is written with a schema the service has never resolved (its own artifact, a
     * different document), so deserialising it needs the registry.
     */
    @Test
    void eventWithAnUncachedSchemaIsHeldWhileTheRegistryIsPausedAndAppliedOnceItReturns() throws Exception {
        UUID transaction = UUID.randomUUID();
        TransactionIngested event = Messaging.event(
                customer, transaction, new BigDecimal("3.0000"), Instant.parse("2026-11-16T10:00:00Z"));
        String artifact = "projection-it-" + UUID.randomUUID();
        byte[] framed;
        try (var serializer = new AvroKafkaSerializer<GenericRecord>()) {
            serializer.configure(Map.of(
                    "apicurio.registry.url", Messaging.registryUrl(REGISTRY),
                    "apicurio.registry.auto-register", true,
                    "apicurio.registry.headers.enabled", false,
                    "apicurio.registry.artifact.artifact-id", artifact), false);
            // Registered now, while the registry is up; the service has never seen this schema id.
            framed = serializer.serialize(Topics.TRANSACTION_INGESTED, withSchema(event, variantSchema(artifact)));
        }

        String registry = REGISTRY.getContainerId();
        DockerClientFactory.instance().client().pauseContainerCmd(registry).exec();
        try {
            Messaging.send(raw, customer.toString(), framed);
            await().during(OUTAGE).atMost(OUTAGE.plus(PATIENCE)).pollInterval(Duration.ofMillis(500))
                    .untilAsserted(() -> {
                        assertThat(rowCount(transaction)).as("not applied while the registry is down").isZero();
                        assertThat(deadLetters()).as("nothing dead-lettered while the registry is down").isEmpty();
                    });
        } finally {
            DockerClientFactory.instance().client().unpauseContainerCmd(registry).exec();
        }

        awaitRow(transaction);
        assertThat(deadLetters()).isEmpty();
    }

    /** The event's schema with another document: same fields, different content, so a new schema id. */
    private static Schema variantSchema(String marker) {
        String schema = TransactionIngested.getClassSchema().toString();
        String doc = "\"doc\":\"";
        int at = schema.indexOf(doc) + doc.length();
        return new Schema.Parser().parse(schema.substring(0, at) + marker + ". " + schema.substring(at));
    }

    /** The event re-read as a generic record of {@code schema}, which differs from its own only in a document. */
    private static GenericRecord withSchema(TransactionIngested event, Schema schema) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryEncoder encoder = EncoderFactory.get().binaryEncoder(bytes, null);
        new SpecificDatumWriter<>(TransactionIngested.class).write(event, encoder);
        encoder.flush();
        return new GenericDatumReader<GenericRecord>(TransactionIngested.getClassSchema(), schema)
                .read(null, DecoderFactory.get().binaryDecoder(bytes.toByteArray(), null));
    }
}
