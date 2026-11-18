package com.percyvalmasuku.txagg.mocks.generator;

import static org.assertj.core.api.Assertions.assertThat;

import com.percyvalmasuku.txagg.mocks.RunningMock;
import com.percyvalmasuku.txagg.mocks.admin.Source;
import com.percyvalmasuku.txagg.mocks.admin.SourceEmitter;
import com.percyvalmasuku.txagg.mocks.config.MockProperties;
import com.percyvalmasuku.txagg.mocks.TestHttp;
import com.percyvalmasuku.txagg.mocks.fixture.DemoCustomers;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.NestedTestConfiguration;
import org.springframework.test.context.TestPropertySource;

/** The background generator appends records with no request when on, and nothing when off. */
class GeneratorTest {

    private static final Duration SHORT_INTERVAL = Duration.ofMillis(100);

    /** The shipped {@code application.yaml}, with no override, switches the generator on every 20 s. */
    @Test
    void shippedDefaultsAreOnEveryTwentySeconds() throws Exception {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        new YamlPropertySourceLoader()
                .load("application.yaml", new ClassPathResource("application.yaml"))
                .forEach(environment.getPropertySources()::addLast);

        MockProperties properties = Binder.get(environment).bind("txagg.mock", MockProperties.class).get();

        assertThat(properties.generator())
                .isEqualTo(new MockProperties.Generator(true, Duration.ofSeconds(20)));
    }

    /** With the property absent, the generator's condition matches; {@code false} switches it off. */
    @Test
    void conditionMatchesWhenThePropertyIsAbsent() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withBean(DemoCustomers.class)
                .withBean(Clock.class, Clock::systemUTC)
                .withBean(MockProperties.class, () -> new MockProperties(
                        1, new MockProperties.Generator(true, Duration.ofHours(1))))
                .withBean(SourceEmitter.class, () -> new SourceEmitter() {
                    @Override
                    public Source source() {
                        return Source.CARD;
                    }

                    @Override
                    public List<String> emit(UUID customerId, int count, Instant transactedAt) {
                        return List.of();
                    }

                    @Override
                    public Set<UUID> customers() {
                        return Set.of();
                    }
                })
                .withUserConfiguration(BackgroundGenerator.class);

        runner.run(context -> assertThat(context).hasSingleBean(BackgroundGenerator.class));
        runner.withPropertyValues("txagg.mock.generator.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(BackgroundGenerator.class));
    }

    /** The only test that runs the mock with its generator on. */
    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    @SpringBootTest(
            webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
            properties = {
                "management.otlp.metrics.export.enabled=false",
                "management.tracing.export.otlp.enabled=false",
                "txagg.mock.generator.enabled=true",
                "txagg.mock.generator.interval=100ms"
            })
    class On {

        @Value("${local.server.port}")
        private int port;

        @Test
        void recordsKeepArrivingForEveryDemoCustomerWithoutAnyRequest() {
            TestHttp http = new TestHttp(port);
            List<UUID> customers = DemoCustomers.load();
            List<Long> before = totals(http, customers);

            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            boolean grown = false;
            while (!grown && System.nanoTime() < deadline) {
                LockSupport.parkNanos(SHORT_INTERVAL.toNanos());
                List<Long> now = totals(http, customers);
                grown = true;
                for (int i = 0; i < now.size(); i++) {
                    grown &= now.get(i) >= before.get(i) + 2;
                }
            }

            assertThat(grown)
                    .as("every demo customer received at least two generated card, EFT, cash-voucher and POS records")
                    .isTrue();
        }
    }

    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    @RunningMock
    @TestPropertySource(properties = "txagg.mock.generator.interval=100ms")
    class Off {

        @Value("${local.server.port}")
        private int port;

        @Autowired
        private ApplicationContext context;

        @Test
        void nothingIsAppended() {
            TestHttp http = new TestHttp(port);
            List<UUID> customers = DemoCustomers.load();
            List<Long> before = totals(http, customers);

            LockSupport.parkNanos(SHORT_INTERVAL.multipliedBy(5).toNanos());

            assertThat(context.getBeanNamesForType(BackgroundGenerator.class)).isEmpty();
            assertThat(totals(http, customers)).isEqualTo(before);
        }
    }

    /** Each customer's card total, then EFT total, then cash-voucher total, then POS total. */
    private static List<Long> totals(TestHttp http, List<UUID> customers) {
        List<Long> totals = new ArrayList<>(customers.stream().map(http::cardTotal).toList());
        totals.addAll(customers.stream().map(http::eftTotal).toList());
        totals.addAll(customers.stream().map(http::voucherTotal).toList());
        totals.addAll(customers.stream().map(http::posTotal).toList());
        return totals;
    }
}
