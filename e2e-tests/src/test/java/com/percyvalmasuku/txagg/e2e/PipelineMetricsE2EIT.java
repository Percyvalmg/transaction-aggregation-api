package com.percyvalmasuku.txagg.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The outbox and dead-letter metrics of Story 7.1, read as an operator reads them: PromQL through
 * Grafana's Prometheus datasource proxy. A poison record, bytes no Avro deserializer can read, is
 * written to the ingested topic with the broker's own console producer; both consumers of the topic
 * dead-letter it and count it.
 */
class PipelineMetricsE2EIT {

    private static final String INGESTED = "txagg.transaction.ingested.v1";
    /** One export step (5 s under compose.e2e.yaml) and the poll that consumes the record. */
    private static final Duration EXPORTED = Duration.ofMinutes(2);

    /** The service's dead-lettered counter of the ingested topic, per series (one per instance). */
    private static Map<String, Double> deadLettered(String service) {
        return Prometheus.bySeries(Prometheus.DEAD_LETTERED + "{job=\"" + service + "\",topic=\"" + INGESTED + "\"}");
    }

    /**
     * Whether a series of the counter rose by one since {@code baseline}: a series new since then (a
     * restarted instance) counts from 0, and so does one whose value fell (a counter reset).
     */
    private static boolean roseByOne(String service, Map<String, Double> baseline) {
        return deadLettered(service).entrySet().stream().anyMatch(series -> {
            double before = baseline.getOrDefault(series.getKey(), 0.0);
            return series.getValue() >= (series.getValue() < before ? 0 : before) + 1;
        });
    }

    @Test
    void aPoisonRecordIsCountedAsDeadLetteredByBothConsumersOfItsTopic() {
        // The counters are registered at zero: wait for their first export before reading the baseline.
        Await.until("both consumers export the dead-lettered counter", EXPORTED,
                () -> !deadLettered("categoriser-service").isEmpty() && !deadLettered("query-api").isEmpty());
        Map<String, Double> categoriser = deadLettered("categoriser-service");
        Map<String, Double> queryApi = deadLettered("query-api");

        Stack.compose("exec", "-T", "kafka", "sh", "-c",
                "echo 'not an avro record' | KAFKA_HEAP_OPTS=-Xmx64m /opt/kafka/bin/kafka-console-producer.sh"
                        + " --bootstrap-server localhost:9092 --topic " + INGESTED);

        Await.until("the categoriser counts the poison record dead-lettered", EXPORTED,
                () -> roseByOne("categoriser-service", categoriser));
        Await.until("query-api counts the poison record dead-lettered", EXPORTED,
                () -> roseByOne("query-api", queryApi));
        assertThat(roseByOne("categoriser-service", categoriser)).as("categoriser dead-lettered").isTrue();
        assertThat(roseByOne("query-api", queryApi)).as("query-api dead-lettered").isTrue();
    }

    @Test
    void theOutboxBacklogAndTheRelaysPublishesAreExported() {
        Await.until("the relay's published rows are counted", EXPORTED, () -> Prometheus.scalar(
                "sum(txagg_outbox_relay_publishes_total{job=\"ingestion-service\",outcome=\"published\"})") > 0);
        for (String gauge : List.of("txagg_outbox_pending", "txagg_outbox_parked", "txagg_outbox_oldest_pending_age_seconds")) {
            assertThat(Prometheus.series("max(" + gauge + "{job=\"ingestion-service\"})")).as(gauge).isOne();
        }
        assertThat(Prometheus.scalar("max(txagg_outbox_parked{job=\"ingestion-service\"})"))
                .as("no row is parked in a healthy run").isZero();
    }
}
