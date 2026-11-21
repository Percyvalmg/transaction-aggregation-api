package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.percyvalmasuku.txagg.query.application.ApplyTransition;
import com.percyvalmasuku.txagg.query.application.Transition;
import com.percyvalmasuku.txagg.query.domain.ReadTransaction;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Rollups move with the read model (AD-9): after any sequence of ingested and categorised events,
 * with redeliveries, lower rule-set versions and either order, every {@code daily_rollup} row equals
 * the sum over {@code read_transaction} for its key, and every key of {@code read_transaction} has
 * its row. Sequences are generated from a seed, applied one by one, and once from several threads
 * at the same time. Customer overrides (Story 5.4) are among the transitions, and an override racing
 * categorised events ends overridden whatever the order.
 */
class RollupReconciliationIT {

    private static final QueryDatabase DATABASE = QueryDatabase.fresh();

    /** Keys whose rollup differs from the sum of its transactions, including a missing or extra row. */
    private static final String MISMATCHES = """
            select count(*)
              from (select customer_id, business_date, currency, source, direction,
                           coalesce(category_code, '(pending)') as category_code, sum(amount) as amount
                      from query.read_transaction
                     group by customer_id, business_date, currency, source, direction, category_code) expected
              full join query.daily_rollup actual
                using (customer_id, business_date, currency, source, direction, category_code)
             where expected.amount is distinct from actual.amount""";

    private static final List<String> CATEGORIES =
            List.of("UTILITIES", "INSURANCE", "SALES_REVENUE", "TRANSFERS", "UNCATEGORISED");
    /** Around midnight in Johannesburg (22:00 UTC), so business dates differ from UTC dates. */
    private static final Instant EARLIEST = Instant.parse("2026-11-16T20:00:00Z");

    /** The code of each generated override; transitions compare by identity, so a redelivery is found too. */
    private static final Map<Transition, String> OVERRIDES = Collections.synchronizedMap(new IdentityHashMap<>());

    private static ConfigurableApplicationContext context;
    private static ApplyTransition applyTransition;

    @BeforeAll
    static void start() {
        context = DATABASE.startWithoutWebOrKafka();
        applyTransition = context.getBean(ApplyTransition.class);
    }

    @AfterAll
    static void stop() {
        if (context != null) {
            context.close();
        }
    }

    @BeforeEach
    void empty() throws Exception {
        DATABASE.asAdmin("truncate query.read_transaction, query.daily_rollup");
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10})
    void everyRollupEqualsTheSumOfItsTransactionsAfterAnySequence(long seed) throws Exception {
        // Applied one by one, the override a transaction ends with is the last one sent while its row existed.
        Set<UUID> stored = new HashSet<>();
        Map<UUID, String> lastOverride = new HashMap<>();
        for (Transition transition : sequence(new Random(seed), 40)) {
            applyTransition.apply(transition);
            String override = OVERRIDES.get(transition);
            if (override == null) {
                stored.add(transition.transactionId());
            } else if (stored.contains(transition.transactionId())) {
                lastOverride.put(transition.transactionId(), override);
            }
        }

        assertReconciled();
        assertThat(lastOverride).as("some overrides found their row").isNotEmpty();
        assertThat(overridden()).isEqualTo(lastOverride);
    }

    @Test
    void everyRollupEqualsTheSumOfItsTransactionsWhenEventsAreAppliedConcurrently() throws Exception {
        applyConcurrently(sequence(new Random(42), 200));

        assertReconciled();
    }

    @Test
    void aRollupHoldsTheSumOfManyAmountsOfTheLargestSize() throws Exception {
        UUID customer = UUID.randomUUID();
        for (int i = 0; i < 3; i++) {
            applyTransition.apply(Transition.ingested(ReadTransactions.pending(customer, ReadTransaction.Source.CARD,
                    "ZAR", ReadTransaction.Direction.DEBIT, "999999999999999.9999", EARLIEST)));
        }

        assertThat(DATABASE.asAdmin("select amount from query.daily_rollup"))
                .containsExactly("2999999999999999.9997");
        assertThat(DATABASE.asAdmin(MISMATCHES)).containsExactly("0");
    }

    @Test
    void aRollupThatNoLongerMatchesFailsTheTransitionAndRollsBackTheRow() throws Exception {
        ReadTransaction ingested = ReadTransactions.pending(UUID.randomUUID(), ReadTransaction.Source.CARD, "ZAR",
                ReadTransaction.Direction.DEBIT, "10", EARLIEST);
        applyTransition.apply(Transition.ingested(ingested));
        DATABASE.asAdmin("delete from query.daily_rollup");
        Transition categorised = Transition.categorised(ingested.categorised("UTILITIES", 1));

        assertThatThrownBy(() -> applyTransition.apply(categorised)).isInstanceOf(IllegalStateException.class);

        assertThat(DATABASE.asAdmin("select categorisation_status from query.read_transaction"))
                .containsExactly("PENDING");
        assertThat(DATABASE.asAdmin("select count(*) from query.daily_rollup")).containsExactly("0");
    }

    @Test
    void anOverrideRacingCategorisedEventsEndsOverriddenInEitherOrderAndTheRollupsReconcile() throws Exception {
        Random random = new Random(54);
        List<Transition> racing = new ArrayList<>();
        Map<UUID, String> chosen = new HashMap<>();
        for (int i = 0; i < 100; i++) {
            ReadTransaction ingested = ReadTransactions.pending(UUID.randomUUID(), ReadTransaction.Source.EFT, "ZAR",
                    ReadTransaction.Direction.DEBIT, (1 + random.nextInt(999)) + ".25", EARLIEST);
            applyTransition.apply(Transition.ingested(ingested));
            String code = randomCategory(random);
            chosen.put(ingested.transactionId(), code);
            racing.add(Transition.overridden(ingested.transactionId(), ingested.customerId(), code, EARLIEST));
            for (int version = 1; version <= 3; version++) {
                racing.add(Transition.categorised(ingested.categorised(randomCategory(random), version)));
            }
        }
        Collections.shuffle(racing, random);

        applyConcurrently(racing);

        assertThat(DATABASE.asAdmin("select count(*) from query.read_transaction")).containsExactly("100");
        assertThat(overridden()).isEqualTo(chosen);
        assertThat(DATABASE.asAdmin(MISMATCHES)).containsExactly("0");
    }

    /** The category of every overridden transaction, by id. */
    private static Map<UUID, String> overridden() throws Exception {
        Map<UUID, String> codes = new HashMap<>();
        for (String row : DATABASE.asAdmin("select transaction_id || ' ' || category_code from query.read_transaction"
                + " where categorisation_status = 'OVERRIDDEN'")) {
            String[] cells = row.split(" ");
            codes.put(UUID.fromString(cells[0]), cells[1]);
        }
        return codes;
    }

    /** Applies {@code transitions} from eight threads at once and waits for all of them. */
    private static void applyConcurrently(List<Transition> transitions) throws Exception {
        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            List<Future<ApplyTransition.Outcome>> applied = new ArrayList<>();
            for (Transition transition : transitions) {
                applied.add(threads.submit(() -> applyTransition.apply(transition)));
            }
            for (Future<ApplyTransition.Outcome> outcome : applied) {
                outcome.get(1, TimeUnit.MINUTES);
            }
        }
    }

    private static String randomCategory(Random random) {
        return CATEGORIES.get(random.nextInt(CATEGORIES.size()));
    }

    private static void assertReconciled() throws Exception {
        assertThat(DATABASE.asAdmin("select count(*) from query.daily_rollup").getFirst())
                .as("the sequence wrote rollups")
                .isNotEqualTo("0");
        assertThat(DATABASE.asAdmin("select count(*) from query.daily_rollup where category_code = '(pending)'"))
                .as("some transactions are still awaiting categorisation")
                .isNotEqualTo(List.of("0"));
        assertThat(DATABASE.asAdmin(MISMATCHES)).containsExactly("0");
    }

    /** The events of {@code count} transactions of two customers, shuffled together. */
    private static List<Transition> sequence(Random random, int count) {
        List<UUID> customers = List.of(UUID.randomUUID(), UUID.randomUUID());
        ReadTransaction.Source[] sources = ReadTransaction.Source.values();
        ReadTransaction.Direction[] directions = ReadTransaction.Direction.values();
        List<Transition> transitions = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ReadTransaction ingested = ReadTransactions.pending(
                    customers.get(random.nextInt(customers.size())),
                    sources[random.nextInt(sources.length)],
                    random.nextBoolean() ? "ZAR" : "USD",
                    directions[random.nextInt(directions.length)],
                    (1 + random.nextInt(99_999)) + "." + random.nextInt(100),
                    EARLIEST.plusSeconds(random.nextInt(30 * 3600)));
            transitions.addAll(eventsOf(ingested, random));
        }
        Collections.shuffle(transitions, random);
        return transitions;
    }

    /**
     * One transaction's events: its ingested event once or twice, up to three categorised events of
     * random category and rule-set version, and up to two overrides by its customer, any of them
     * possibly redelivered (an override sent again).
     */
    private static List<Transition> eventsOf(ReadTransaction ingested, Random random) {
        List<Transition> events = new ArrayList<>();
        events.add(Transition.ingested(ingested));
        int categorisations = random.nextInt(4);
        for (int i = 0; i < categorisations; i++) {
            events.add(Transition.categorised(ingested.categorised(randomCategory(random), 1 + random.nextInt(3))));
        }
        int overrides = random.nextInt(3);
        for (int i = 0; i < overrides; i++) {
            String code = randomCategory(random);
            Transition override =
                    Transition.overridden(ingested.transactionId(), ingested.customerId(), code, EARLIEST.plusSeconds(i));
            OVERRIDES.put(override, code);
            events.add(override);
        }
        int redeliveries = random.nextInt(3);
        for (int i = 0; i < redeliveries; i++) {
            events.add(events.get(random.nextInt(events.size())));
        }
        return events;
    }
}
