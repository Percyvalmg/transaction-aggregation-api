package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.percyvalmasuku.txagg.contracts.Topics;
import com.percyvalmasuku.txagg.contracts.events.TransactionCategorised;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The categorised projection of Story 3.4 on PostgreSQL, Kafka and Apicurio Registry, all on the
 * compose images: the test publishes both events itself, as ingestion-service and
 * categoriser-service would, and watches the read model and the categorised dead-letter topic.
 */
@ExtendWith(OutputCaptureExtension.class)
class CategorisedProjectionIT {

    private static final Duration PATIENCE = Duration.ofSeconds(60);
    private static final String DLT = Topics.TRANSACTION_CATEGORISED + ".txagg.query.dlt";

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();
    private static final KafkaContainer KAFKA = Messaging.kafka();
    private static final GenericContainer<?> REGISTRY = Messaging.registry();

    private static ConfigurableApplicationContext context;
    private static KafkaProducer<String, Object> avro;
    private static KafkaProducer<String, byte[]> raw;

    private final UUID customer = UUID.randomUUID();
    private final String key = customer.toString();

    @BeforeAll
    static void start() throws Exception {
        Messaging.createIngestedTopic(KAFKA);
        Messaging.createTopic(KAFKA, Topics.TRANSACTION_CATEGORISED);
        Map<String, Object> properties = new HashMap<>(DATABASE.properties());
        properties.put("txagg.kafka.bootstrap-servers", KAFKA.getBootstrapServers());
        properties.put("txagg.registry.url", Messaging.registryUrl(REGISTRY));
        context = new SpringApplicationBuilder(QueryApiApplication.class, CapturedSpans.class)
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

    private TransactionIngested ingested(UUID transaction) {
        return Messaging.event(customer, transaction, new BigDecimal("42.5000"), Instant.parse("2026-11-16T23:30:00Z"));
    }

    private RecordMetadata sendIngested(TransactionIngested event) throws Exception {
        return Messaging.send(avro, Topics.TRANSACTION_INGESTED, key, event);
    }

    private <V> RecordMetadata sendCategorised(KafkaProducer<String, V> producer, V event) throws Exception {
        return Messaging.send(producer, Topics.TRANSACTION_CATEGORISED, key, event);
    }

    /** The row as JSON, or null when there is none. */
    private static ObjectNode row(UUID transaction) throws Exception {
        List<String> rows = DATABASE.asAdmin("select row_to_json(r)::text from query.read_transaction r"
                + " where transaction_id = '" + transaction + "'");
        return rows.isEmpty() ? null : (ObjectNode) JsonMapper.shared().readTree(rows.getFirst());
    }

    /** The row with its row version: equal text means no write at all. */
    private static String snapshot(UUID transaction) throws Exception {
        return DATABASE.asAdmin("select xmin::text || ' ' || row_to_json(r)::text from query.read_transaction r"
                + " where transaction_id = '" + transaction + "'").getFirst();
    }

    private static void awaitRow(UUID transaction, String status, String categoryCode, Integer rulesetVersion) {
        await().atMost(PATIENCE).pollInterval(Duration.ofMillis(250)).untilAsserted(() -> {
            ObjectNode row = row(transaction);
            assertThat(row).as("row of " + transaction).isNotNull();
            assertThat(row.get("categorisation_status").asString()).isEqualTo(status);
            assertThat(row.get("category_code").isNull() ? null : row.get("category_code").asString())
                    .isEqualTo(categoryCode);
            assertThat(row.get("ruleset_version").isNull() ? null : row.get("ruleset_version").asInt())
                    .isEqualTo(rulesetVersion);
        });
    }

    /**
     * Sends a categorised marker for a new transaction and waits for it: same key, same partition of
     * the categorised topic, so every categorised record sent before it has been applied.
     */
    private void drainCategorised() throws Exception {
        UUID marker = UUID.randomUUID();
        sendCategorised(avro, Messaging.categorised(ingested(marker), "UTILITIES", 1));
        awaitRow(marker, "CATEGORISED", "UTILITIES", 1);
    }

    private List<ConsumerRecord<String, byte[]>> deadLetters() {
        return Messaging.records(KAFKA, DLT).stream().filter(dead -> key.equals(dead.key())).toList();
    }

    private static String header(ConsumerRecord<?, ?> consumed, String name) {
        Header header = consumed.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    @Test
    void aPendingTransactionTakesTheCategoryStatusAndRulesetOfItsCategorisedEvent(CapturedOutput output)
            throws Exception {
        UUID transaction = UUID.randomUUID();
        TransactionIngested ingested = ingested(transaction);
        sendIngested(ingested);
        awaitRow(transaction, "PENDING", null, null);

        sendCategorised(avro, Messaging.categorised(ingested, "STOCK_AND_SUPPLIES", 2));

        awaitRow(transaction, "CATEGORISED", "STOCK_AND_SUPPLIES", 2);
        // NFR5: ids, source and category code only.
        assertThat(output.getAll()).contains("TransactionCategorised applied to the read model", "STOCK_AND_SUPPLIES")
                .doesNotContain("Synthetic purchase", "****1234");
    }

    @Test
    void theTwoEventsGiveTheSameRowInEitherOrderAndALateIngestedEventWritesNothing() throws Exception {
        UUID ingestedFirst = UUID.randomUUID();
        UUID categorisedFirst = UUID.randomUUID();
        TransactionIngested one = ingested(ingestedFirst);
        TransactionIngested two = ingested(categorisedFirst);

        sendIngested(one);
        awaitRow(ingestedFirst, "PENDING", null, null);
        sendCategorised(avro, Messaging.categorised(one, "UNCATEGORISED", 1));
        sendCategorised(avro, Messaging.categorised(two, "UNCATEGORISED", 1));
        awaitRow(ingestedFirst, "CATEGORISED", "UNCATEGORISED", 1);
        awaitRow(categorisedFirst, "CATEGORISED", "UNCATEGORISED", 1);
        String inserted = snapshot(categorisedFirst);

        sendIngested(two);
        // Same key, same partition of the ingested topic: once the marker is in, so is the event before it.
        UUID marker = UUID.randomUUID();
        sendIngested(ingested(marker));
        awaitRow(marker, "PENDING", null, null);

        assertThat(snapshot(categorisedFirst)).as("the late ingested event writes nothing").isEqualTo(inserted);
        assertThat(withoutIds(row(categorisedFirst))).isEqualTo(withoutIds(row(ingestedFirst)));
    }

    /** The row without the fields that differ between two transactions by construction. */
    private static ObjectNode withoutIds(ObjectNode row) {
        row.remove(List.of("transaction_id", "source_txn_id"));
        return row;
    }

    @Test
    void aLowerRulesetVersionChangesNothingAnEqualOrHigherOneAppliesAndARedeliveryWritesNothing()
            throws Exception {
        UUID transaction = UUID.randomUUID();
        TransactionIngested ingested = ingested(transaction);
        TransactionCategorised version3 = Messaging.categorised(ingested, "UTILITIES", 3);
        sendCategorised(avro, version3);
        awaitRow(transaction, "CATEGORISED", "UTILITIES", 3);
        String applied = snapshot(transaction);

        sendCategorised(avro, Messaging.categorised(ingested, "INSURANCE", 2));
        sendCategorised(avro, version3);
        drainCategorised();
        assertThat(snapshot(transaction)).as("lower version and redelivery write nothing").isEqualTo(applied);

        sendCategorised(avro, Messaging.categorised(ingested, "INSURANCE", 3));
        awaitRow(transaction, "CATEGORISED", "INSURANCE", 3);
        sendCategorised(avro, Messaging.categorised(ingested, "TELECOMS_AND_INTERNET", 4));
        awaitRow(transaction, "CATEGORISED", "TELECOMS_AND_INTERNET", 4);
        assertThat(deadLetters()).isEmpty();
    }

    /**
     * A well-formed code the taxonomy copy lacks (a categoriser on a newer taxonomy file) is refused
     * by the foreign key: held and retried, never dead-lettered, and applied once the copy has it.
     */
    @Test
    void aCategoryCodeTheTaxonomyCopyLacksIsHeldNotDeadLetteredAndAppliedOnceItExists() throws Exception {
        UUID transaction = UUID.randomUUID();
        String code = "LATER_CATEGORY";
        sendCategorised(avro, Messaging.categorised(ingested(transaction), code, 1));

        Duration outage = Duration.ofSeconds(8);
        await().during(outage).atMost(outage.plus(PATIENCE)).pollInterval(Duration.ofMillis(500))
                .untilAsserted(() -> {
                    assertThat(row(transaction)).as("not applied without the category").isNull();
                    assertThat(deadLetters()).as("nothing dead-lettered").isEmpty();
                });
        DATABASE.asAdmin("insert into query.category (code, group_code, name, excluded_from_spend, position)"
                + " values ('" + code + "', 'OPERATING', 'Later category', false, 1000)");

        awaitRow(transaction, "CATEGORISED", code, 1);
        assertThat(deadLetters()).isEmpty();
    }

    @Test
    void poisonOnTheCategorisedTopicIsDeadLetteredToItsOwnTopicAndConsumptionContinues(CapturedOutput output)
            throws Exception {
        List<RecordMetadata> sent = new ArrayList<>();
        byte[] garbage = "not an Apicurio-framed Avro value".getBytes(StandardCharsets.UTF_8);
        sent.add(sendCategorised(raw, garbage));
        sent.add(sendCategorised(raw, null));
        TransactionCategorised badUuid = Messaging.categorised(ingested(UUID.randomUUID()), "UTILITIES", 1);
        badUuid.getTransaction().setTransactionId("not-a-uuid");
        sent.add(sendCategorised(avro, badUuid));
        sent.add(sendCategorised(avro, Messaging.categorised(ingested(UUID.randomUUID()), "UTILITIES", 0)));
        sent.add(sendCategorised(avro, Messaging.categorised(ingested(UUID.randomUUID()), "groceries", 1)));

        drainCategorised();

        try (var admin = Messaging.admin(KAFKA)) {
            TopicDescription description = admin.describeTopics(List.of(DLT)).allTopicNames().get().get(DLT);
            assertThat(description.partitions()).hasSize(Messaging.PARTITIONS);
        }
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(deadLetters()).hasSize(sent.size()));
        List<ConsumerRecord<String, byte[]>> deadLetters = deadLetters();
        assertThat(deadLetters).allSatisfy(dead -> {
            assertThat(dead.partition()).as("same partition as the source record").isEqualTo(sent.getFirst().partition());
            assertThat(header(dead, "kafka_dlt-original-topic")).isEqualTo(Topics.TRANSACTION_CATEGORISED);
        });
        assertThat(deadLetters.getFirst().value()).as("original bytes").isEqualTo(garbage);
        assertThat(header(deadLetters.get(0), "kafka_dlt-exception-cause-fqcn")
                        + header(deadLetters.get(0), "kafka_dlt-exception-fqcn"))
                .contains("DeserializationException");
        assertThat(deadLetters.subList(1, deadLetters.size())).allSatisfy(dead -> assertThat(
                        header(dead, "kafka_dlt-exception-cause-fqcn") + header(dead, "kafka_dlt-exception-fqcn"))
                .contains("InvalidEventException"));
        assertThat(Messaging.records(KAFKA, Topics.TRANSACTION_INGESTED + ".txagg.query.dlt"))
                .noneMatch(dead -> key.equals(dead.key()));
        assertThat(output.getAll()).doesNotContain("Synthetic purchase", "****1234");
    }

    /**
     * Both projections continue the trace of their record's {@code traceparent}: each consume span is
     * a child of the span the header names, tagged with the transaction and event ids only.
     */
    @Test
    void bothProjectionsContinueTheTraceOfTheirRecordsTraceparent() throws Exception {
        String traceId = UUID.randomUUID().toString().replace("-", "");
        String relaySpanId = traceId.substring(0, 16);
        String categoriserSpanId = traceId.substring(16);
        UUID transaction = UUID.randomUUID();
        TransactionIngested ingested = ingested(transaction);
        TransactionCategorised categorised = Messaging.categorised(ingested, "UTILITIES", 1);

        avro.send(traced(Topics.TRANSACTION_INGESTED, ingested, traceId, relaySpanId)).get();
        awaitRow(transaction, "PENDING", null, null);
        avro.send(traced(Topics.TRANSACTION_CATEGORISED, categorised, traceId, categoriserSpanId)).get();
        awaitRow(transaction, "CATEGORISED", "UTILITIES", 1);

        await().atMost(PATIENCE).untilAsserted(() -> assertThat(consumeSpans(traceId))
                .extracting(SpanData::getParentSpanId)
                .contains(relaySpanId, categoriserSpanId));
        assertThat(consumeSpans(traceId)).extracting(SpanData::getParentSpanId)
                .containsOnly(relaySpanId, categoriserSpanId);
        assertThat(consumeSpans(traceId)).allSatisfy(span -> {
            assertThat(span.getAttributes().get(AttributeKey.stringKey("transactionId")))
                    .isEqualTo(transaction.toString());
            assertThat(span.getAttributes().get(AttributeKey.stringKey("eventId"))).isIn(
                    ingested.getEventId(), categorised.getEventId());
        });
    }

    private ProducerRecord<String, Object> traced(String topic, Object event, String traceId, String parentSpanId) {
        ProducerRecord<String, Object> traced = new ProducerRecord<>(topic, key, event);
        traced.headers().add("traceparent",
                ("00-" + traceId + "-" + parentSpanId + "-01").getBytes(StandardCharsets.US_ASCII));
        return traced;
    }

    private static List<SpanData> consumeSpans(String traceId) {
        return CapturedSpans.ofTrace(traceId).stream().filter(span -> span.getKind() == SpanKind.CONSUMER).toList();
    }
}
