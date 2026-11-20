package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.contracts.events.CanonicalTransaction;
import com.percyvalmasuku.txagg.contracts.events.Direction;
import com.percyvalmasuku.txagg.contracts.events.Source;
import com.percyvalmasuku.txagg.contracts.events.TransactionCategorised;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import io.apicurio.registry.serde.avro.AvroKafkaSerializer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.Serializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Kafka and Apicurio Registry on the compose images, configured as compose configures them: broker
 * topic auto-creation off, registry with the global {@code BACKWARD} rule. The test plays
 * ingestion-service: it declares the ingested topic and publishes events itself.
 */
final class Messaging {

    static final int PARTITIONS = 3;

    private static GenericContainer<?> sharedRegistry;

    private Messaging() {}

    static KafkaContainer kafka() {
        KafkaContainer kafka = new KafkaContainer(ComposeFile.image("kafka"))
                .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");
        kafka.start();
        return kafka;
    }

    /** One registry for every test class; a test that pauses it unpauses it before it ends. */
    static synchronized GenericContainer<?> registry() {
        if (sharedRegistry == null) {
            sharedRegistry = new GenericContainer<>(ComposeFile.image("registry"))
                    .withEnv("APICURIO_RULES_GLOBAL_COMPATIBILITY", "BACKWARD")
                    .withExposedPorts(8080, 9000)
                    .waitingFor(Wait.forHttp("/health/ready").forPort(9000).forStatusCode(200)
                            .withStartupTimeout(Duration.ofMinutes(2)));
            sharedRegistry.start();
        }
        return sharedRegistry;
    }

    static String registryUrl(GenericContainer<?> registry) {
        return "http://" + registry.getHost() + ":" + registry.getMappedPort(8080) + "/apis/registry/v3";
    }

    /** Declares {@code txagg.transaction.ingested.v1} as ingestion-service does. */
    static void createIngestedTopic(KafkaContainer kafka) throws Exception {
        createTopic(kafka, Topics.TRANSACTION_INGESTED);
    }

    /** Declares {@code topic} as its producing service does, with {@link #PARTITIONS} partitions. */
    static void createTopic(KafkaContainer kafka, String topic) throws Exception {
        try (Admin admin = admin(kafka)) {
            admin.createTopics(List.of(new NewTopic(topic, PARTITIONS, (short) 1))).all().get();
        }
    }

    static Admin admin(KafkaContainer kafka) {
        return Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()));
    }

    /** Values through Apicurio, as the outbox relay sends them. */
    static KafkaProducer<String, Object> avroProducer(KafkaContainer kafka, GenericContainer<?> registry) {
        AvroKafkaSerializer<Object> values = new AvroKafkaSerializer<>();
        values.configure(Map.of(
                "apicurio.registry.url", registryUrl(registry),
                "apicurio.registry.auto-register", true,
                "apicurio.registry.headers.enabled", false), false);
        return producer(kafka, values);
    }

    static KafkaProducer<String, byte[]> rawProducer(KafkaContainer kafka) {
        return producer(kafka, new ByteArraySerializer());
    }

    private static <V> KafkaProducer<String, V> producer(KafkaContainer kafka, Serializer<V> values) {
        return new KafkaProducer<>(
                Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                        ProducerConfig.ACKS_CONFIG, "all"),
                new StringSerializer(),
                values);
    }

    /** Sends one record to the ingested topic and waits for its acknowledgement. */
    static <V> RecordMetadata send(KafkaProducer<String, V> producer, String key, V value) throws Exception {
        return send(producer, Topics.TRANSACTION_INGESTED, key, value);
    }

    /** Sends one record to {@code topic} and waits for its acknowledgement. */
    static <V> RecordMetadata send(KafkaProducer<String, V> producer, String topic, String key, V value)
            throws Exception {
        return producer.send(new ProducerRecord<>(topic, key, value)).get();
    }

    /**
     * The categorised event categoriser-service would emit for {@code ingested}: its transaction
     * copied unmodified, the event id derived from the ingested one and the rule-set version.
     */
    static TransactionCategorised categorised(TransactionIngested ingested, String categoryCode, int rulesetVersion) {
        String name = ingested.getEventId() + "/" + rulesetVersion;
        return TransactionCategorised.newBuilder()
                .setEventId(UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)).toString())
                .setOccurredAt(Instant.parse("2026-11-17T08:00:01Z"))
                .setTransaction(CanonicalTransaction.newBuilder(ingested.getTransaction()).build())
                .setCategoryCode(categoryCode)
                .setStrategyId("MCC")
                .setRulesetVersion(rulesetVersion)
                .build();
    }

    static TransactionIngested event(UUID customer, UUID transaction, BigDecimal amount, Instant transactedAt) {
        return TransactionIngested.newBuilder()
                .setEventId(UUID.randomUUID().toString())
                .setOccurredAt(Instant.parse("2026-11-17T08:00:00Z"))
                .setTransaction(CanonicalTransaction.newBuilder()
                        .setTransactionId(transaction.toString())
                        .setCustomerId(customer.toString())
                        .setSource(Source.CARD)
                        .setSourceTxnId("C-" + transaction)
                        .setAmount(amount)
                        .setCurrency("ZAR")
                        .setDirection(Direction.DEBIT)
                        .setTransactedAt(transactedAt)
                        .setDescription("Synthetic purchase")
                        .setMcc("5411")
                        .setMaskedCardRef("****1234")
                        .build())
                .build();
    }

    /** Every record of {@code topic}, raw, from the beginning to the current end of each partition. */
    static List<ConsumerRecord<String, byte[]>> records(KafkaContainer kafka, String topic) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        List<ConsumerRecord<String, byte[]>> records = new ArrayList<>();
        try (KafkaConsumer<String, byte[]> consumer =
                new KafkaConsumer<>(config, new StringDeserializer(), new ByteArrayDeserializer())) {
            List<TopicPartition> partitions = consumer.partitionsFor(topic).stream()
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
}
