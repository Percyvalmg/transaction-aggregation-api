package com.percyvalmasuku.txagg.contracts;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.contracts.events.CanonicalTransaction;
import com.percyvalmasuku.txagg.contracts.events.Direction;
import com.percyvalmasuku.txagg.contracts.events.Source;
import com.percyvalmasuku.txagg.contracts.events.TransactionCategorised;
import com.percyvalmasuku.txagg.contracts.events.TransactionIngested;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.avro.LogicalTypes;
import org.apache.avro.Schema;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.DecoderFactory;
import org.apache.avro.io.EncoderFactory;
import org.apache.avro.specific.SpecificDatumReader;
import org.apache.avro.specific.SpecificDatumWriter;
import org.junit.jupiter.api.Test;

/** The event contracts of Story 1.5: schemas, topic name and the shared Kafka client settings. */
class EventContractsTest {

    private static final String NAMESPACE = "com.percyvalmasuku.txagg.contracts.events";

    @Test
    void eventSchemasLiveInTheEventsNamespace() {
        assertThat(TransactionIngested.getClassSchema().getNamespace()).isEqualTo(NAMESPACE);
        assertThat(CanonicalTransaction.getClassSchema().getNamespace()).isEqualTo(NAMESPACE);
        assertThat(TransactionIngested.class.getPackageName()).isEqualTo(NAMESPACE);
    }

    @Test
    void ingestedEventEmbedsTheCanonicalTransactionWithEventIdAndOccurredAt() {
        Schema event = TransactionIngested.getClassSchema();

        assertThat(event.getFields()).extracting(Schema.Field::name)
                .containsExactly("eventId", "occurredAt", "transaction");
        assertThat(event.getField("transaction").schema()).isEqualTo(CanonicalTransaction.getClassSchema());
        assertThat(event.getField("occurredAt").schema().getLogicalType()).isEqualTo(LogicalTypes.timestampMillis());
    }

    @Test
    void categorisedEventEmbedsTheCanonicalTransactionAndAddsTheCategoryCodeNeverAName() {
        Schema event = TransactionCategorised.getClassSchema();

        assertThat(event.getNamespace()).isEqualTo(NAMESPACE);
        assertThat(event.getFields()).extracting(Schema.Field::name).containsExactly(
                "eventId", "occurredAt", "transaction", "categoryCode", "strategyId", "rulesetVersion");
        assertThat(event.getField("transaction").schema()).isEqualTo(CanonicalTransaction.getClassSchema());
        assertThat(event.getField("occurredAt").schema().getLogicalType()).isEqualTo(LogicalTypes.timestampMillis());
        assertThat(event.getField("categoryCode").schema().getType()).isEqualTo(Schema.Type.STRING);
        assertThat(event.getField("strategyId").schema().getType()).isEqualTo(Schema.Type.STRING);
        assertThat(event.getField("rulesetVersion").schema().getType()).isEqualTo(Schema.Type.INT);
        assertThat(event.getFields()).extracting(Schema.Field::name)
                .noneMatch(name -> name.toLowerCase(Locale.ROOT).contains("name"));
    }

    @Test
    void canonicalTransactionHasTheFieldsOfAd5() {
        Schema transaction = CanonicalTransaction.getClassSchema();

        assertThat(transaction.getFields()).extracting(Schema.Field::name).containsExactly(
                "transactionId", "customerId", "source", "sourceTxnId", "amount", "currency", "direction",
                "transactedAt", "description", "mcc", "maskedCardRef");
        assertThat(transaction.getField("amount").schema().getLogicalType()).isEqualTo(LogicalTypes.decimal(19, 4));
        assertThat(transaction.getField("transactedAt").schema().getLogicalType())
                .isEqualTo(LogicalTypes.timestampMillis());
        assertThat(transaction.getField("source").schema().getEnumSymbols())
                .containsExactly("CARD", "EFT", "CASH_VOUCHER", "POS");
        assertThat(transaction.getField("direction").schema().getEnumSymbols()).containsExactly("CREDIT", "DEBIT");
        for (String nullable : new String[] {"mcc", "maskedCardRef"}) {
            Schema.Field field = transaction.getField(nullable);
            assertThat(field.schema().isNullable()).as(nullable).isTrue();
            assertThat(field.defaultVal()).as(nullable).isEqualTo(org.apache.avro.JsonProperties.NULL_VALUE);
        }
    }

    @Test
    void anEventSurvivesABinaryRoundTripAsASpecificRecord() throws IOException {
        TransactionIngested event = TransactionIngested.newBuilder()
                .setEventId(UUID.randomUUID().toString())
                .setOccurredAt(Instant.parse("2026-11-16T10:00:00.123Z"))
                .setTransaction(CanonicalTransaction.newBuilder()
                        .setTransactionId(UUID.randomUUID().toString())
                        .setCustomerId(UUID.randomUUID().toString())
                        .setSource(Source.CARD)
                        .setSourceTxnId("C-1")
                        .setAmount(new BigDecimal("1234.5600"))
                        .setCurrency("ZAR")
                        .setDirection(Direction.DEBIT)
                        .setTransactedAt(Instant.parse("2026-11-15T22:30:00Z"))
                        .setDescription("Synthetic purchase")
                        .setMcc(null)
                        .setMaskedCardRef("****1234")
                        .build())
                .build();

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryEncoder encoder = EncoderFactory.get().binaryEncoder(bytes, null);
        new SpecificDatumWriter<>(TransactionIngested.class).write(event, encoder);
        encoder.flush();
        // Avro checks this system property before it instantiates a generated class.
        TransactionIngested read = new SpecificDatumReader<>(TransactionIngested.class)
                .read(null, DecoderFactory.get().binaryDecoder(bytes.toByteArray(), null));

        assertThat(System.getProperty("org.apache.avro.SERIALIZABLE_PACKAGES")).isEqualTo(NAMESPACE);
        assertThat(read).isEqualTo(event);
        assertThat(read.getTransaction().getAmount()).isEqualByComparingTo("1234.56");
    }

    @Test
    void topicNamesAreTheVersionedTopicsOfAd5() {
        assertThat(Topics.TRANSACTION_INGESTED).isEqualTo("txagg.transaction.ingested.v1");
        assertThat(Topics.TRANSACTION_CATEGORISED).isEqualTo("txagg.transaction.categorised.v1");
    }

    @Test
    void sharedKafkaPropertiesHoldTheSerialisersRegistryAndDeliverySettings() throws IOException {
        Properties shared = new Properties();
        try (InputStream in = EventContractsTest.class.getClassLoader().getResourceAsStream("txagg-kafka.properties")) {
            assertThat(in).as("txagg-kafka.properties on the classpath").isNotNull();
            shared.load(in);
        }

        assertThat(shared).containsAllEntriesOf(Map.of(
                "spring.kafka.producer.key-serializer", "org.apache.kafka.common.serialization.StringSerializer",
                "spring.kafka.consumer.key-deserializer", "org.apache.kafka.common.serialization.StringDeserializer",
                "spring.kafka.producer.value-serializer", "io.apicurio.registry.serde.avro.AvroKafkaSerializer",
                "spring.kafka.consumer.value-deserializer",
                "org.springframework.kafka.support.serializer.ErrorHandlingDeserializer",
                "spring.kafka.producer.acks", "all",
                "spring.kafka.producer.properties.enable.idempotence", "true",
                "spring.kafka.consumer.auto-offset-reset", "earliest",
                "spring.kafka.properties.apicurio.registry.url", "${txagg.registry.url}",
                "spring.kafka.properties.apicurio.registry.auto-register", "true",
                "spring.kafka.properties.apicurio.registry.use-specific-avro-reader", "true"))
                .containsEntry("spring.kafka.properties.apicurio.registry.headers.enabled", "false")
                .containsEntry(
                        "spring.kafka.consumer.properties.spring.deserializer.value.delegate.class",
                        "io.apicurio.registry.serde.avro.AvroKafkaDeserializer");
    }
}
