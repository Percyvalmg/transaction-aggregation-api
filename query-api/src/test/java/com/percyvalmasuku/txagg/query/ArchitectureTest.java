package com.percyvalmasuku.txagg.query;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Enforces AD-13 on the service, and proves each rule bites by evaluating it on the violating
 * classes under {@code archfixture}: the skeleton's layers are still empty, and an empty package
 * passes any rule.
 */
class ArchitectureTest {

    private static final String SERVICE = "com.percyvalmasuku.txagg.query";
    private static final String FIXTURE = SERVICE + ".archfixture";
    private static final int JAVA_25_CLASS_FILE_MAJOR = 69;

    private static final JavaClasses SERVICE_CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(SERVICE);

    /** A test-scope stand-in for the contracts module, which is still empty. */
    private static final String CONTRACTS_FIXTURE = "com.percyvalmasuku.txagg.contracts.archfixture";

    private static final JavaClasses FIXTURE_CLASSES =
            new ClassFileImporter().importPackages(FIXTURE, CONTRACTS_FIXTURE);

    static List<Function<String, ArchRule>> rules() {
        return List.of(
                ArchitectureRules::layerDependencies,
                ArchitectureRules::readEndpointsAreTheOnlyInboundUserOfOutbound,
                ArchitectureRules::everyClassLivesInALayer,
                ArchitectureRules::domainIsFreeOfSpring,
                ArchitectureRules::coreIsFreeOfInfrastructureLibraries,
                ArchitectureRules::coreUsesNoFloatingPoint,
                ArchitectureRules::onlyConfigReadsTheSystemClock,
                ArchitectureRules::onlyApplicationWritesTheReadModel);
    }

    @ParameterizedTest
    @MethodSource("rules")
    void serviceObeysTheRule(Function<String, ArchRule> rule) {
        rule.apply(SERVICE).check(SERVICE_CLASSES);
    }

    @Test
    void archUnitReadsJava25Classes() throws IOException {
        assertThat(SERVICE_CLASSES.contain(QueryApiApplication.class)).isTrue();
        assertThat(SERVICE_CLASSES.stream().noneMatch(c -> c.getPackageName().startsWith(FIXTURE)))
                .as("fixtures stay out of the service import")
                .isTrue();
        try (InputStream in = QueryApiApplication.class.getResourceAsStream(
                        QueryApiApplication.class.getSimpleName() + ".class");
                DataInputStream data = new DataInputStream(in)) {
            data.readInt(); // magic
            data.readUnsignedShort(); // minor
            assertThat(data.readUnsignedShort()).isEqualTo(JAVA_25_CLASS_FILE_MAJOR);
        }
    }

    @Test
    void layerRuleFailsOnForbiddenDependencies() {
        List<String> violations = violations(ArchitectureRules.layerDependencies(FIXTURE));

        assertThat(violations)
                .anyMatch(violation("domain.DomainUsesApplication", "application.SomePort"))
                .anyMatch(violation("application.ApplicationUsesAdapter", "adapter.out.OutboundImplementsPort"))
                .anyMatch(violation("application.ApplicationUsesInbound", "adapter.in.SomeListener"))
                .anyMatch(violation("adapter.in.InboundUsesConfig", "config.SomeConfig"))
                .anyMatch(violation("domain.DomainUsesContracts", CONTRACTS_FIXTURE + ".ContractStub"))
                .anyMatch(violation("application.ApplicationUsesContracts", CONTRACTS_FIXTURE + ".ContractStub"))
                .noneMatch(originatesIn("adapter.out.OutboundImplementsPort"))
                .noneMatch(originatesIn("adapter.out.OutboundUsesContracts"));
    }

    @Test
    void inboundRuleAllowsOnlyRestToPersistence() {
        List<String> violations =
                violations(ArchitectureRules.readEndpointsAreTheOnlyInboundUserOfOutbound(FIXTURE));

        assertThat(violations)
                .anyMatch(violation("adapter.in.InboundUsesOutbound", "adapter.out.OutboundImplementsPort"))
                .anyMatch(violation("adapter.in.kafka.ListenerUsesPersistence", "adapter.out.persistence.SomeQuery"))
                .anyMatch(violation("adapter.in.rest.RestUsesMessaging", "adapter.out.messaging.SomeProducer"))
                .noneMatch(originatesIn("adapter.in.rest.RestReadsQueryClass"));
    }

    @Test
    void layerMembershipRuleFailsOutsideTheFiveLayers() {
        List<String> violations = violations(ArchitectureRules.everyClassLivesInALayer(FIXTURE));

        assertThat(violations)
                .anyMatch(mentions("util.StrayHelper"))
                .anyMatch(mentions("RootPackageHelper"))
                .noneMatch(originatesIn("FixtureApplication"))
                .noneMatch(originatesIn("domain.DomainUsesDouble"))
                .hasSize(2);
    }

    @Test
    void domainRuleFailsOnAnySpringType() {
        List<String> violations = violations(ArchitectureRules.domainIsFreeOfSpring(FIXTURE));

        assertThat(violations)
                .anyMatch(violation("domain.DomainUsesSpringStereotype", "org.springframework.stereotype.Component"))
                .noneMatch(originatesIn("application.ApplicationUsesSpringStereotype"));
    }

    @Test
    void libraryRuleFailsOnEachForbiddenLibrary() {
        List<String> violations =
                violations(ArchitectureRules.coreIsFreeOfInfrastructureLibraries(FIXTURE));

        assertThat(violations)
                .anyMatch(violation("domain.DomainUsesJdbc", "java.sql.Connection"))
                .anyMatch(violation("domain.DomainUsesDataSource", "javax.sql.DataSource"))
                .anyMatch(violation("domain.DomainUsesSpringWeb", "org.springframework.http."))
                .anyMatch(violation("application.ApplicationUsesSpringWebClient", "org.springframework.web."))
                .anyMatch(violation("application.ApplicationUsesSpringKafka", "org.springframework.kafka."))
                .anyMatch(violation("application.ApplicationUsesKafkaClients", "org.apache.kafka."))
                .anyMatch(violation("application.ApplicationUsesSpringJdbc", "org.springframework.jdbc."))
                .noneMatch(originatesIn("adapter.out.OutboundUsesJdbc"));
    }

    @Test
    void floatingPointRuleFailsOnFloatAndDouble() {
        List<String> violations = violations(ArchitectureRules.coreUsesNoFloatingPoint(FIXTURE));

        assertThat(violations)
                .anyMatch(violation("domain.DomainUsesDouble", "double in field amount"))
                .anyMatch(violation("domain.DomainUsesFloat", "float in return type"))
                .anyMatch(violation("application.ApplicationUsesBoxedDouble", "java.lang.Double"))
                .anyMatch(violation("application.ApplicationCallsDoubleValue", "java.math.BigDecimal.doubleValue()"))
                .anyMatch(violation("domain.DomainConstructsBigDecimalFromDouble", "java.math.BigDecimal.<init>(double)"))
                .noneMatch(originatesIn("domain.DomainUsesInjectedClock"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "domain.DomainReadsSystemClock                 | calls method <java.time.Instant.now()>",
        "application.ApplicationReadsLocalDate         | calls method <java.time.LocalDate.now(java.time.ZoneId)>",
        "adapter.out.OutboundReadsCurrentTimeMillis    | calls method <java.lang.System.currentTimeMillis()>",
        "adapter.out.OutboundCreatesDate               | calls constructor <java.util.Date.<init>()>",
        "adapter.out.OutboundCreatesGregorianCalendar  | calls constructor <java.util.GregorianCalendar.<init>(java.util.TimeZone)>",
        "adapter.in.InboundUsesSystemClock             | calls method <java.time.Clock.systemUTC()>",
        "adapter.in.InboundUsesCalendar                | calls method <java.util.Calendar.getInstance()>",
        "adapter.in.InboundReferencesDateConstructor   | references constructor <java.util.Date.<init>()>",
        "application.ApplicationReferencesInstantNow   | references method <java.time.Instant.now()>",
        "domain.DomainUsesInstantSource                | calls method <java.time.InstantSource.system()>"
    })
    void clockRuleFailsOnEachWayOfReadingTheSystemClock(String fixtureClass, String access) {
        List<String> violations = violations(ArchitectureRules.onlyConfigReadsTheSystemClock(FIXTURE));

        assertThat(violations).anyMatch(violation(fixtureClass, access));
    }

    @Test
    void clockRuleAllowsAnInjectedClockNanoTimeAndConfig() {
        List<String> violations = violations(ArchitectureRules.onlyConfigReadsTheSystemClock(FIXTURE));

        assertThat(violations)
                .noneMatch(mentions("domain.DomainUsesInjectedClock"))
                .noneMatch(mentions("adapter.out.OutboundMeasuresElapsedTime"))
                .noneMatch(mentions("config.ConfigReadsSystemClock"));
    }

    @Test
    void readModelWriteRuleFailsOnAWriteOutsideApplication() {
        List<String> violations = violations(ArchitectureRules.onlyApplicationWritesTheReadModel(FIXTURE));

        assertThat(violations)
                .anyMatch(violation("adapter.in.kafka.ListenerWritesReadModel", "application.ReadModelStore.update"))
                .anyMatch(violation("adapter.in.kafka.ListenerWritesReadModel", "application.ReadModelStore.insert"))
                .anyMatch(violation("adapter.in.kafka.ListenerWritesRollups", "application.DailyRollupStore.add"))
                .noneMatch(mentions("application.SomeUseCase"))
                .noneMatch(mentions("adapter.out.persistence.SomeReadModelStore"))
                .noneMatch(mentions("adapter.in.kafka.ListenerLocksReadModel"));
    }

    private static List<String> violations(ArchRule rule) {
        List<String> details = rule.evaluate(FIXTURE_CLASSES).getFailureReport().getDetails();
        assertThat(details).as("rule must fail on the fixtures: %s", rule.getDescription()).isNotEmpty();
        return details;
    }

    /** A violation reported against the fixture class whose detail names the offending target. */
    private static Predicate<String> violation(String fixtureClass, String target) {
        return detail -> detail.contains(FIXTURE + "." + fixtureClass) && detail.contains(target);
    }

    private static Predicate<String> mentions(String fixtureClass) {
        return detail -> detail.contains(FIXTURE + "." + fixtureClass);
    }

    /** True when the violation is reported against the class itself, not merely naming it as a target. */
    private static Predicate<String> originatesIn(String fixtureClass) {
        String name = FIXTURE + "." + fixtureClass;
        return detail -> detail.startsWith(name)
                || (detail.contains("<" + name) && detail.indexOf("<" + name) == detail.indexOf('<'));
    }
}
