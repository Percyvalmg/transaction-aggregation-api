package com.percyvalmasuku.txagg.ingestion.adapter.out.metrics;

import com.percyvalmasuku.txagg.ingestion.adapter.out.messaging.RelayOutcomes;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The outbox backlog and the relay's outcomes as Micrometer meters, exported over OTLP with the
 * rest of the service's meters:
 *
 * <ul>
 *   <li>{@value #PENDING}: rows not yet published and not parked;
 *   <li>{@value #PARKED}: rows parked after too many row-specific failures, no longer published;
 *   <li>{@value #OLDEST_PENDING_AGE}, in seconds: age of the oldest pending row's event, 0 when
 *       none is pending;
 *   <li>{@value #PUBLISHES}, tagged {@code outcome}: {@code published} for each row a committed batch
 *       published, {@code failed} for each row of a batch that rolled back and stays pending. A
 *       rolled-back batch's rows may include some the broker had already acknowledged; they are
 *       counted {@code failed} here and {@code published} again when a later batch resends them.
 * </ul>
 *
 * <p>The three gauges read one snapshot of the outbox, taken at most once per
 * {@link #SNAPSHOT_TTL} (and again at once if the clock steps back). The gauges are read on the
 * meter-export thread, so each statement of a snapshot gives up after {@link #READ_TIMEOUT}: a
 * snapshot that cannot be read in time reports no value (NaN) rather than stalling the export of
 * every other meter. Pending rows are counted through the relay's partial index
 * ({@code outbox_pending_ix}), parked rows through their own ({@code outbox_parked_ix}). Every meter
 * is registered at zero when the adapter is built. No tag but {@code outcome} is ever added: never a
 * customer id or any field of a transaction (AD-14).
 */
public class MicrometerOutboxMetrics implements RelayOutcomes {

    public static final String PENDING = "txagg.outbox.pending";
    public static final String PARKED = "txagg.outbox.parked";
    public static final String OLDEST_PENDING_AGE = "txagg.outbox.oldest.pending.age";
    public static final String PUBLISHES = "txagg.outbox.relay.publishes";
    public static final String OUTCOME_TAG = "outcome";

    /** Longest time one snapshot of the outbox serves the gauges. */
    static final Duration SNAPSHOT_TTL = Duration.ofSeconds(1);

    /** Longest time one statement of a snapshot may run before it is cancelled. */
    static final Duration READ_TIMEOUT = Duration.ofSeconds(2);

    /** What the gauges show at one moment. */
    record Backlog(long pending, long parked, Instant oldestPending) {}

    private final Supplier<Backlog> backlog;
    private final Clock clock;
    private final Counter published;
    private final Counter failed;
    private Backlog snapshot;
    private Instant snapshotAt = Instant.MIN;

    /** Reads the backlog from the service's {@code outbox} table, each statement bounded by {@link #READ_TIMEOUT}. */
    public MicrometerOutboxMetrics(MeterRegistry registry, DataSource dataSource, Clock clock) {
        this(registry, reader(dataSource), clock);
    }

    MicrometerOutboxMetrics(MeterRegistry registry, Supplier<Backlog> backlog, Clock clock) {
        Objects.requireNonNull(registry, "registry");
        this.backlog = Objects.requireNonNull(backlog, "backlog");
        this.clock = Objects.requireNonNull(clock, "clock");
        Gauge.builder(PENDING, this, metrics -> metrics.current(Backlog::pending))
                .description("Outbox rows not yet published and not parked")
                .register(registry);
        Gauge.builder(PARKED, this, metrics -> metrics.current(Backlog::parked))
                .description("Outbox rows parked after too many row-specific failures; no longer published")
                .register(registry);
        Gauge.builder(OLDEST_PENDING_AGE, this, MicrometerOutboxMetrics::oldestPendingAgeSeconds)
                .description("Age of the oldest pending outbox row's event; 0 when none is pending")
                .baseUnit("seconds")
                .register(registry);
        this.published = publishes(registry, "published");
        this.failed = publishes(registry, "failed");
    }

    private static Counter publishes(MeterRegistry registry, String outcome) {
        return Counter.builder(PUBLISHES)
                .description("Outbox rows the relay published, or whose batch failed and stays pending, by outcome;"
                        + " a failed batch's rows may include some already acknowledged, counted published"
                        + " again when resent")
                .tag(OUTCOME_TAG, outcome)
                .register(registry);
    }

    @Override
    public void published(int rows) {
        if (rows > 0) {
            published.increment(rows);
        }
    }

    @Override
    public void failed(int rows) {
        if (rows > 0) {
            failed.increment(rows);
        }
    }

    private double current(ToLongFunction<Backlog> value) {
        Backlog now = snapshot();
        return now == null ? Double.NaN : value.applyAsLong(now);
    }

    private double oldestPendingAgeSeconds() {
        Backlog now = snapshot();
        if (now == null) {
            return Double.NaN;
        }
        if (now.oldestPending() == null) {
            return 0;
        }
        Duration age = Duration.between(now.oldestPending(), clock.instant());
        return age.isNegative() ? 0 : age.toMillis() / 1000.0;
    }

    /**
     * The backlog, read again once the last snapshot is older than {@link #SNAPSHOT_TTL} or the clock
     * has stepped back behind it; null when unreadable.
     */
    private synchronized Backlog snapshot() {
        Instant now = clock.instant();
        if (now.isBefore(snapshotAt) || !now.isBefore(snapshotAt.plus(SNAPSHOT_TTL))) {
            try {
                snapshot = backlog.get();
            } catch (RuntimeException _) {
                // The database is out of reach or too slow: the gauges show no value rather than a stale one.
                snapshot = null;
            }
            snapshotAt = now;
        }
        return snapshot;
    }

    private static Supplier<Backlog> reader(DataSource dataSource) {
        JdbcTemplate template = new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource"));
        template.setQueryTimeout(Math.toIntExact(READ_TIMEOUT.toSeconds()));
        JdbcClient jdbc = JdbcClient.create(template);
        return () -> read(jdbc);
    }

    /** One statement whose two counts each match a partial index, so neither scans the published rows. */
    private static Backlog read(JdbcClient jdbc) {
        return jdbc.sql("""
                        select count(*) as pending,
                               min(occurred_at) as oldest_pending,
                               (select count(*) from outbox where failed_at is not null) as parked
                          from outbox
                         where published_at is null and failed_at is null
                        """)
                .query((rs, row) -> {
                    OffsetDateTime oldest = rs.getObject("oldest_pending", OffsetDateTime.class);
                    return new Backlog(rs.getLong("pending"), rs.getLong("parked"),
                            oldest == null ? null : oldest.toInstant());
                })
                .single();
    }
}
