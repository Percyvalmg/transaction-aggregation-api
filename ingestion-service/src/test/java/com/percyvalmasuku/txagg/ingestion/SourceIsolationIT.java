package com.percyvalmasuku.txagg.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.percyvalmasuku.txagg.ingestion.adapter.in.scheduler.PollUnitObservation;
import com.percyvalmasuku.txagg.ingestion.adapter.out.metrics.MicrometerIngestionMetrics;
import com.percyvalmasuku.txagg.ingestion.adapter.out.persistence.JdbcIngestionStore;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.NonTransientSourceException;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.card.CardTransactionSource;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.cashvoucher.CashVoucherTransactionSource;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.eft.EftTransactionSource;
import com.percyvalmasuku.txagg.ingestion.adapter.out.source.pos.PosTransactionSource;
import com.percyvalmasuku.txagg.ingestion.application.FetchSourceForCustomer;
import com.percyvalmasuku.txagg.ingestion.application.TransactionSource;
import com.percyvalmasuku.txagg.ingestion.application.UnitOutcome;
import com.percyvalmasuku.txagg.ingestion.domain.Source;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.composite.CompositeMeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * One source failing or hung leaves the other three alone: each adapter is proxied with its own
 * retry, circuit breaker and bulkhead, and the scheduler polls each source on its own execution.
 * Faults are injected through the admin endpoint of the packaged {@code mock-sources} image, never
 * a stub. The breaker's open wait is shortened to {@link #OPEN_WAIT}, and the POS response timeout
 * lengthened so a hung POS call stays in flight.
 */
class SourceIsolationIT extends SharedDatabaseContext {

    private static final Duration OPEN_WAIT = Duration.ofSeconds(2);
    private static final Duration POS_RESPONSE_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration PATIENCE = Duration.ofSeconds(60);
    private static final int SEED_RECORDS = 25;
    private static final List<String> INSTANCES = List.of("card", "eft", "cash-voucher", "pos");

    private static final MockSources MOCK = MockSources.start();

    @DynamicPropertySource
    static void sources(DynamicPropertyRegistry registry) {
        registry.add("txagg.ingestion.card.base-url", MOCK::baseUrl);
        registry.add("txagg.ingestion.eft.base-url", MOCK::baseUrl);
        registry.add("txagg.ingestion.cash-voucher.base-url", MOCK::baseUrl);
        registry.add("txagg.ingestion.pos.base-url", MOCK::baseUrl);
        registry.add("txagg.ingestion.pos.response-timeout", () -> POS_RESPONSE_TIMEOUT.toSeconds() + "s");
        registry.add("resilience4j.circuitbreaker.configs.default.wait-duration-in-open-state",
                () -> OPEN_WAIT.toMillis() + "ms");
    }

    @AfterAll
    static void stopTheMock() {
        MOCK.resetAllFaults();
        MOCK.close();
    }

    @Autowired
    private FetchSourceForCustomer unit;

    @Autowired
    private List<TransactionSource> adapters;

    @Autowired
    private PosTransactionSource pos;

    @Autowired
    private EftTransactionSource eft;

    @Autowired
    private CircuitBreakerRegistry breakers;

    @Autowired
    private BulkheadRegistry bulkheads;

    @Autowired
    private RetryRegistry retries;

    @Autowired
    private MeterRegistry meters;

    private final List<UUID> customers = MockSources.demoCustomers();

    @BeforeEach
    void everySourceNormalAndEveryBreakerClosed() {
        MOCK.resetAllFaults();
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        await().atMost(PATIENCE).until(() -> bulkheads.getAllBulkheads().stream()
                .allMatch(bulkhead -> bulkhead.getMetrics().getAvailableConcurrentCalls() == 2));
    }

    @Test
    void eachAdapterIsProxiedWithItsOwnRetryBreakerAndBulkheadFromApplicationYaml() {
        assertThat(adapters).hasSize(4).allSatisfy(adapter -> assertThat(AopUtils.isAopProxy(adapter))
                .as(adapter.source().name()).isTrue());
        assertThat(List.of(CardTransactionSource.RESILIENCE_INSTANCE, EftTransactionSource.RESILIENCE_INSTANCE,
                        CashVoucherTransactionSource.RESILIENCE_INSTANCE, PosTransactionSource.RESILIENCE_INSTANCE))
                .isEqualTo(INSTANCES);
        assertThat(breakers.getAllCircuitBreakers()).extracting(CircuitBreaker::getName)
                .containsAll(INSTANCES);
        assertThat(bulkheads.getAllBulkheads()).extracting(Bulkhead::getName).containsAll(INSTANCES);
        assertThat(retries.getAllRetries()).extracting(Retry::getName).containsAll(INSTANCES);

        assertThat(breakers.circuitBreaker("pos")).isNotSameAs(breakers.circuitBreaker("card"));
        assertThat(bulkheads.bulkhead("pos")).isNotSameAs(bulkheads.bulkhead("card"));
    }

    @Test
    void theIngestionCountersAndEachInstancesBreakerAndBulkheadMetersAreInTheRegistry() {
        for (Source source : Source.values()) {
            for (String outcome : List.of("success", "failure", "rejected")) {
                assertThat(meters.find(MicrometerIngestionMetrics.UNITS)
                        .tag("source", source.name()).tag("outcome", outcome).counter())
                        .as(source + " " + outcome).isNotNull();
            }
            assertThat(meters.find(MicrometerIngestionMetrics.RECORDS_INGESTED).tag("source", source.name()).counter())
                    .as(source.name()).isNotNull();
            assertThat(meters.find(MicrometerIngestionMetrics.RECORDS_REJECTED).tag("source", source.name()).counter())
                    .as(source.name()).isNotNull();
        }
        for (String name : INSTANCES) {
            assertThat(meters.find("resilience4j.circuitbreaker.state").tag("name", name).gauges())
                    .as("breaker state of %s", name).isNotEmpty();
            assertThat(meters.find("resilience4j.circuitbreaker.calls").tag("name", name).meters())
                    .as("breaker calls of %s", name).isNotEmpty();
            assertThat(meters.find("resilience4j.bulkhead.available.concurrent.calls").tag("name", name).gauge())
                    .as("bulkhead of %s", name).isNotNull();
        }
        // The unit and store observations' timers carry the framework's error tag; no customer id.
        Set<String> observed = Set.of(PollUnitObservation.OBSERVATION, JdbcIngestionStore.STORE_OBSERVATION);
        Set<String> tagKeys = meters.getMeters().stream()
                .map(Meter::getId)
                .filter(id -> id.getName().startsWith("txagg.ingestion.") && !observed.contains(id.getName()))
                .flatMap(id -> id.getTags().stream())
                .map(Tag::getKey)
                .collect(Collectors.toSet());
        assertThat(tagKeys).as("tags of txagg.ingestion.* meters").containsExactlyInAnyOrder("source", "outcome");
        Set<String> observationTagKeys = meters.getMeters().stream()
                .map(Meter::getId)
                .filter(id -> observed.contains(id.getName()))
                .flatMap(id -> id.getTags().stream())
                .map(Tag::getKey)
                .collect(Collectors.toSet());
        assertThat(observationTagKeys).as("tags of the unit and store observations").isSubsetOf("source", "error");
    }

    @Test
    void eachBreakerCountsOnlyTransientFailuresWithTheConfiguredWindow() {
        INSTANCES.forEach(this::assertBreakerConfig);
    }

    @Test
    void eachBulkheadAndRetryHasTheConfiguredLimits() {
        INSTANCES.forEach(this::assertBulkheadAndRetryConfig);
    }

    private void assertBreakerConfig(String name) {
        CircuitBreakerConfig breaker = breakers.circuitBreaker(name).getCircuitBreakerConfig();
        assertThat(breaker.getSlidingWindowType()).as(name).isEqualTo(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED);
        assertThat(breaker.getSlidingWindowSize()).as(name).isEqualTo(10);
        assertThat(breaker.getMinimumNumberOfCalls()).as(name).isEqualTo(5);
        assertThat(breaker.getFailureRateThreshold()).as(name).isEqualTo(50f);
        assertThat(breaker.isAutomaticTransitionFromOpenToHalfOpenEnabled()).as(name).isTrue();
        assertThat(breaker.getPermittedNumberOfCallsInHalfOpenState()).as(name).isEqualTo(2);
        assertThat(breaker.getWaitIntervalFunctionInOpenState().apply(1)).as(name).isEqualTo(OPEN_WAIT.toMillis());
        // Only transient failures count; a bulkhead rejection is not a failure of the source.
        assertThat(breaker.getIgnoreExceptionPredicate().test(new NonTransientSourceException("x"))).as(name).isTrue();
        assertThat(breaker.getIgnoreExceptionPredicate().test(
                BulkheadFullException.createBulkheadFullException(bulkheads.bulkhead(name)))).as(name).isTrue();
        assertThat(breaker.getIgnoreExceptionPredicate().test(new IllegalStateException("x"))).as(name).isFalse();
        assertThat(breaker.getRecordExceptionPredicate().test(new IllegalStateException("x"))).as(name).isTrue();
    }

    private void assertBulkheadAndRetryConfig(String name) {
        assertThat(bulkheads.bulkhead(name).getBulkheadConfig().getMaxConcurrentCalls()).as(name).isEqualTo(2);
        assertThat(bulkheads.bulkhead(name).getBulkheadConfig().getMaxWaitDuration()).as(name).isZero();
        RetryConfig retry = retries.retry(name).getRetryConfig();
        assertThat(retry.getMaxAttempts()).as(name).isEqualTo(3);
        assertThat(retry.getIntervalBiFunction().apply(1, null)).as(name).isEqualTo(500L);
        assertThat(retry.getExceptionPredicate().test(new IllegalStateException("x"))).as(name).isTrue();
        assertThat(retry.getExceptionPredicate().test(new UncheckedIOException(new IOException("x")))).as(name).isTrue();
        assertThat(retry.getExceptionPredicate().test(new NonTransientSourceException("x"))).as(name).isFalse();
        assertThat(retry.getExceptionPredicate().test(
                CallNotPermittedException.createCallNotPermittedException(breakers.circuitBreaker(name))))
                .as(name).isFalse();
        assertThat(retry.getExceptionPredicate().test(
                BulkheadFullException.createBulkheadFullException(bulkheads.bulkhead(name)))).as(name).isFalse();
    }

    @Test
    void aFailingSourceOpensOnlyItsOwnBreakerThenRecoversByItselfAndIngestsWhatArrivedExactlyOnce() {
        UUID customer = customers.getFirst();
        MOCK.setFaults("POS", "{\"failNext\":1000}");
        double posFailures = units(Source.POS, "failure");
        double posRejections = units(Source.POS, "rejected");
        double posSuccesses = units(Source.POS, "success");
        double cardSuccesses = units(Source.CARD, "success");
        double posIngested = ingested(Source.POS);
        List<Double> othersFailedOrRejected = othersFailedOrRejected();

        // Each failed unit is three failed attempts; the fifth opens the breaker.
        for (int i = 0; i < 2; i++) {
            assertThat(unit.run(Source.POS, customer).status()).isEqualTo(UnitOutcome.Status.FAILED);
        }
        assertThat(breakers.circuitBreaker("pos").getState()).isEqualTo(CircuitBreaker.State.OPEN);
        int reachedTheMock = MOCK.failNext("POS");
        UnitOutcome rejected = unit.run(Source.POS, customer);
        assertThat(rejected.status()).isEqualTo(UnitOutcome.Status.FAILED);
        assertThat(MOCK.failNext("POS")).as("calls no longer reach the mock").isEqualTo(reachedTheMock);
        assertThat(breakers.circuitBreaker("pos").getMetrics().getNumberOfNotPermittedCalls()).isPositive();
        assertThat(cursor(Source.POS, customer)).as("cursor unchanged").isNull();
        assertThat(rows(Source.POS)).isZero();
        // The second unit's fifth call opens the breaker, which refuses its last retry: that unit,
        // like the third, ends rejected.
        assertThat(List.of(units(Source.POS, "failure"), units(Source.POS, "rejected"), ingested(Source.POS)))
                .as("POS failures, rejections and records ingested")
                .containsExactly(posFailures + 1, posRejections + 2, posIngested);

        // The other three are served and stored meanwhile; their breakers stay closed.
        for (Source other : List.of(Source.CARD, Source.EFT, Source.CASH_VOUCHER)) {
            assertThat(unit.run(other, customer).status()).as(other.name()).isEqualTo(UnitOutcome.Status.SUCCEEDED);
            assertThat(rows(other)).as(other.name()).isEqualTo(SEED_RECORDS);
        }
        for (String name : List.of("card", "eft", "cash-voucher")) {
            assertThat(breakers.circuitBreaker(name).getState()).as(name).isEqualTo(CircuitBreaker.State.CLOSED);
        }
        assertThat(units(Source.CARD, "success")).isEqualTo(cardSuccesses + 1);
        assertThat(othersFailedOrRejected()).as("CARD, EFT and CASH_VOUCHER failures and rejections")
                .isEqualTo(othersFailedOrRejected);
        assertThat(meters.get("resilience4j.circuitbreaker.state").tag("name", "pos").tag("state", "open").gauge()
                .value()).as("the open state, as exported").isEqualTo(1.0);

        // Healed: once the open wait passes, half-open then closed with no manual step.
        MOCK.resetFaults("POS");
        List<String> arrived = MOCK.emit("POS", customer, 3);
        await().atMost(PATIENCE).until(() -> breakers.circuitBreaker("pos").getState() == CircuitBreaker.State.HALF_OPEN);
        UnitOutcome recovered = unit.run(Source.POS, customer);
        assertThat(recovered.status()).isEqualTo(UnitOutcome.Status.SUCCEEDED);
        assertThat(breakers.circuitBreaker("pos").getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(recovered.stored()).isEqualTo(SEED_RECORDS + 3);
        assertThat(storedIds(Source.POS, customer)).containsAll(arrived).hasSize(SEED_RECORDS + 3);
        assertThat(unit.run(Source.POS, customer).stored()).as("exactly once").isZero();
        assertThat(List.of(units(Source.POS, "success"), ingested(Source.POS)))
                .as("POS successes and records ingested")
                .containsExactly(posSuccesses + 2, posIngested + SEED_RECORDS + 3);
        assertThat(cursor(Source.POS, customer)).isEqualTo(MOCK.posEnd(customer));
    }

    @Test
    void aHungSourceFillsOnlyItsOwnBulkheadAndFurtherCallsAreRejectedAtOnce() throws Exception {
        UUID customer = customers.get(1);
        MOCK.setFaults("POS", "{\"hang\":true}");
        Bulkhead posBulkhead = bulkheads.bulkhead("pos");

        CompletableFuture<?> first = CompletableFuture.runAsync(() -> pos.fetchPage(customer, Optional.empty()));
        CompletableFuture<?> second = CompletableFuture.runAsync(() -> pos.fetchPage(customer, Optional.empty()));
        await().atMost(PATIENCE).until(() -> posBulkhead.getMetrics().getAvailableConcurrentCalls() == 0);

        long started = System.nanoTime();
        assertThatThrownBy(() -> pos.fetchPage(customer, Optional.empty())).isInstanceOf(BulkheadFullException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).as("rejected at once").isLessThan(Duration.ofSeconds(1));
        assertThat(eft.fetchPage(customer, Optional.empty()).candidates()).as("EFT is served").isNotEmpty();
        assertThat(bulkheads.bulkhead("eft").getMetrics().getAvailableConcurrentCalls()).isEqualTo(2);
        assertThat(breakers.circuitBreaker("pos").getMetrics().getNumberOfFailedCalls())
                .as("a rejection is not a failure of the source").isZero();

        MOCK.resetFaults("POS");
        first.get(30, TimeUnit.SECONDS);
        second.get(30, TimeUnit.SECONDS);
        assertThat(posBulkhead.getMetrics().getAvailableConcurrentCalls()).isEqualTo(2);
    }

    @Test
    void aTransientFailureIsRetriedAndStoresNothingTwice() {
        UUID customer = customers.get(2);
        MOCK.setFaults("POS", "{\"failNext\":1}");
        long retried = retries.retry("pos").getMetrics().getNumberOfSuccessfulCallsWithRetryAttempt();

        UnitOutcome outcome = unit.run(Source.POS, customer);

        assertThat(outcome.status()).isEqualTo(UnitOutcome.Status.SUCCEEDED);
        assertThat(MOCK.failNext("POS")).isZero();
        assertThat(retries.retry("pos").getMetrics().getNumberOfSuccessfulCallsWithRetryAttempt()).isEqualTo(retried + 1);
        assertThat(outcome.stored()).isEqualTo(SEED_RECORDS);
        assertThat(count("select count(*) from canonical_transaction where source = 'POS'")).isEqualTo(SEED_RECORDS);
        assertThat(count("select count(distinct source_txn_id) from canonical_transaction where source = 'POS'"))
                .isEqualTo(SEED_RECORDS);
    }

    @Test
    void aNonTransientFailureFailsOnlyThatCustomersUnitOnceAndLeavesTheBreakerClosed() {
        UUID stale = customers.getFirst();
        UUID other = customers.get(1);
        // A POS cursor the source does not know, as after a mock restart: it answers 400.
        assertThat(unit.run(Source.POS, stale).status()).isEqualTo(UnitOutcome.Status.SUCCEEDED);
        jdbc.sql("update source_cursor set cursor = 'POS-999999' where source = 'POS' and customer_id = ?")
                .param(stale)
                .update();
        Retry retry = retries.retry("pos");
        CircuitBreaker breaker = breakers.circuitBreaker("pos");
        long notRetried = retry.getMetrics().getNumberOfFailedCallsWithoutRetryAttempt();
        long retriedThenFailed = retry.getMetrics().getNumberOfFailedCallsWithRetryAttempt();
        int recorded = breaker.getMetrics().getNumberOfBufferedCalls();

        for (int i = 0; i < 6; i++) {
            assertThat(unit.run(Source.POS, stale).status()).isEqualTo(UnitOutcome.Status.FAILED);
        }

        assertThat(cursor(Source.POS, stale)).as("cursor unchanged").isEqualTo("POS-999999");
        assertThat(retry.getMetrics().getNumberOfFailedCallsWithoutRetryAttempt()).as("one call each, no retry")
                .isEqualTo(notRetried + 6);
        assertThat(retry.getMetrics().getNumberOfFailedCallsWithRetryAttempt()).isEqualTo(retriedThenFailed);
        assertThat(breaker.getMetrics().getNumberOfBufferedCalls()).as("ignored by the breaker").isEqualTo(recorded);
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(unit.run(Source.POS, other).status()).as("the source's other customers")
                .isEqualTo(UnitOutcome.Status.SUCCEEDED);
        assertThat(storedIds(Source.POS, other)).hasSize(SEED_RECORDS);
    }

    @Test
    void whileOneSourceHangsTheSchedulerKeepsIngestingTheOthers() throws Exception {
        IngestionDatabase database = IngestionDatabase.fresh();
        long seeded = (long) SEED_RECORDS * customers.size();
        Map<String, Object> properties = new HashMap<>(database.properties());
        properties.put("txagg.ingestion.scheduler.enabled", true);
        properties.put("txagg.ingestion.poll-interval", "1s");
        properties.put("txagg.ingestion.card.base-url", MOCK.baseUrl());
        properties.put("txagg.ingestion.eft.base-url", MOCK.baseUrl());
        properties.put("txagg.ingestion.cash-voucher.base-url", MOCK.baseUrl());
        properties.put("txagg.ingestion.pos.base-url", MOCK.baseUrl());
        properties.put("txagg.ingestion.pos.response-timeout", POS_RESPONSE_TIMEOUT.toSeconds() + "s");
        // The OTLP registry, as in the stack; nothing listens here and no step passes during the test.
        properties.put("management.otlp.metrics.export.enabled", true);
        properties.put("management.otlp.metrics.export.url", "http://localhost:9/v1/metrics");
        properties.put("management.otlp.metrics.export.step", "1h");
        MOCK.setFaults("POS", "{\"hang\":true}");

        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(IngestionServiceApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("demo")
                .run(IngestionDatabase.arguments(properties))) {
            assertThat(context.isRunning()).isTrue();
            MeterRegistry registry = context.getBean(MeterRegistry.class);
            Set<MeterRegistry> exporting = registry instanceof CompositeMeterRegistry composite
                    ? composite.getRegistries()
                    : Set.of(registry);
            assertThat(exporting).as("the OTLP registry is active")
                    .extracting(child -> child.getClass().getSimpleName()).contains("OtlpMeterRegistry");
            await().atMost(PATIENCE).untilAsserted(() -> assertThat(rows(database, "CARD")).isEqualTo(seeded));
            await().atMost(PATIENCE).untilAsserted(() -> assertThat(rows(database, "EFT")).isGreaterThanOrEqualTo(seeded));
            await().atMost(PATIENCE).untilAsserted(() -> assertThat(rows(database, "CASH_VOUCHER")).isGreaterThanOrEqualTo(seeded));
            long card = rows(database, "CARD");

            // The last customer: no other test reads its card records.
            List<String> emitted = MOCK.emit("CARD", customers.getLast(), 2);

            // Within a few poll intervals, while every POS call is still held.
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(rows(database, "CARD")).isEqualTo(card + 2));
            assertThat(database.asAdmin("select source_txn_id from ingestion.canonical_transaction where source = 'CARD'"))
                    .containsAll(emitted);
            assertThat(rows(database, "POS")).as("POS is still hung").isZero();
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(
                            registry.get(MicrometerIngestionMetrics.RECORDS_INGESTED).tag("source", "CARD").counter().count())
                    .as("CARD records counted as stored").isEqualTo(card + 2.0));
            assertThat(registry.get(MicrometerIngestionMetrics.UNITS).tag("source", "CARD").tag("outcome", "success")
                    .counter().count()).isPositive();

            MOCK.resetFaults("POS");
            await().atMost(PATIENCE).untilAsserted(() -> assertThat(rows(database, "POS")).isGreaterThanOrEqualTo(seeded));
        } finally {
            MOCK.resetFaults("POS");
        }
    }

    private double units(Source source, String outcome) {
        return meters.get(MicrometerIngestionMetrics.UNITS)
                .tag("source", source.name())
                .tag("outcome", outcome)
                .counter()
                .count();
    }

    private List<Double> othersFailedOrRejected() {
        return List.of(Source.CARD, Source.EFT, Source.CASH_VOUCHER).stream()
                .flatMap(source -> List.of(units(source, "failure"), units(source, "rejected")).stream())
                .toList();
    }

    private double ingested(Source source) {
        return meters.get(MicrometerIngestionMetrics.RECORDS_INGESTED).tag("source", source.name()).counter().count();
    }

    private static long rows(IngestionDatabase database, String source) throws Exception {
        return Long.parseLong(database.asAdmin(
                "select count(*) from ingestion.canonical_transaction where source = '" + source + "'").getFirst());
    }

    private long rows(Source source) {
        return count("select count(*) from canonical_transaction where source = '" + source.name() + "'");
    }

    private List<String> storedIds(Source source, UUID customer) {
        return jdbc.sql("select source_txn_id from canonical_transaction where source = ? and customer_id = ?")
                .param(source.name())
                .param(customer)
                .query(String.class)
                .list();
    }

    private String cursor(Source source, UUID customer) {
        return jdbc.sql("select cursor from source_cursor where source = ? and customer_id = ?")
                .param(source.name())
                .param(customer)
                .query(String.class)
                .optional()
                .orElse(null);
    }
}
