package com.percyvalmasuku.txagg.ingestion;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.Set;

/**
 * The layering rules of the architecture spine (AD-13), written against a root package so the same
 * rules can be evaluated on the service and on the violating fixtures under {@code archfixture}.
 * Services share no code (AD-1), so each service carries its own copy.
 */
final class ArchitectureRules {

    private static final String CONTRACTS = "com.percyvalmasuku.txagg.contracts..";
    private static final String RESILIENCE4J = "io.github.resilience4j.";

    private static final Set<String> FLOATING_POINT =
            Set.of("float", "double", "java.lang.Float", "java.lang.Double");

    private ArchitectureRules() {}

    /** The dependency diagram: an arrow means "may depend on", anything not drawn is forbidden. */
    static ArchRule layerDependencies(String root) {
        return layeredArchitecture()
                .consideringOnlyDependenciesInLayers()
                .withOptionalLayers(true)
                .layer("domain").definedBy(root + ".domain..")
                .layer("application").definedBy(root + ".application..")
                .layer("adapter.in").definedBy(root + ".adapter.in..")
                .layer("adapter.out").definedBy(root + ".adapter.out..")
                .layer("config").definedBy(root + ".config..")
                .layer("contracts").definedBy(CONTRACTS)
                .whereLayer("domain")
                .mayOnlyBeAccessedByLayers("application", "adapter.in", "adapter.out", "config")
                .whereLayer("application")
                .mayOnlyBeAccessedByLayers("adapter.in", "adapter.out", "config")
                .whereLayer("adapter.in").mayOnlyBeAccessedByLayers("config")
                .whereLayer("adapter.out").mayOnlyBeAccessedByLayers("config")
                .whereLayer("config").mayNotBeAccessedByAnyLayer()
                .whereLayer("contracts")
                .mayOnlyBeAccessedByLayers("adapter.in", "adapter.out", "config");
    }

    /**
     * Every class lives in one of the five layer packages, so every class is bound by the rules
     * above. The only exception is the {@code *Application} class in the root package.
     */
    static ArchRule everyClassLivesInALayer(String root) {
        return classes()
                .that().resideInAPackage(root + "..")
                .and(DescribedPredicate.describe(
                        "are neither the Application class of the root package nor a package-info",
                        (JavaClass javaClass) -> !javaClass.getSimpleName().equals("package-info")
                                && !(javaClass.getPackageName().equals(root)
                                        && javaClass.getSimpleName().endsWith("Application"))))
                .should().resideInAnyPackage(
                        root + ".domain..",
                        root + ".application..",
                        root + ".adapter.in..",
                        root + ".adapter.out..",
                        root + ".config..")
                .as("every class except the Application class resides in a layer package")
                .allowEmptyShould(true);
    }

    /** {@code domain} has no framework imports at all. */
    static ArchRule domainIsFreeOfSpring(String root) {
        return noClasses()
                .that().resideInAPackage(root + ".domain..")
                .should().dependOnClassesThat().resideInAPackage("org.springframework..")
                .as("domain depends on nothing from Spring")
                .allowEmptyShould(true);
    }

    /**
     * No Spring Web, Spring Kafka, JDBC, JPA, Resilience4j or Micrometer meters in {@code domain} and
     * {@code application}: outcomes are measured through the {@code IngestionMetrics} port.
     */
    static ArchRule coreIsFreeOfInfrastructureLibraries(String root) {
        return noClasses()
                .that().resideInAnyPackage(root + ".domain..", root + ".application..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework.web..",
                        "org.springframework.http..",
                        "org.springframework.kafka..",
                        "org.apache.kafka..",
                        "java.sql..",
                        "javax.sql..",
                        "org.springframework.jdbc..",
                        "jakarta.persistence..",
                        "org.springframework.data.jpa..",
                        "org.springframework.orm..",
                        "org.hibernate..",
                        "io.github.resilience4j..",
                        "io.micrometer.core..")
                .as("domain and application use no Spring Web, Spring Kafka, JDBC, JPA, Resilience4j or Micrometer")
                .allowEmptyShould(true);
    }

    /** Money is never floating point: no {@code float} or {@code double} in {@code domain} and {@code application}. */
    static ArchRule coreUsesNoFloatingPoint(String root) {
        return classes()
                .that().resideInAnyPackage(root + ".domain..", root + ".application..")
                .should(notUseFloatingPoint())
                .as("domain and application use no float or double")
                .allowEmptyShould(true);
    }

    /** Time comes from the injected {@code Clock}; only {@code config} may read the system clock. */
    static ArchRule onlyConfigReadsTheSystemClock(String root) {
        return noClasses()
                .that().resideInAPackage(root + "..")
                .and().resideOutsideOfPackage(root + ".config..")
                .should().accessTargetWhere(readsTheSystemClock())
                .as("no class outside config reads the system clock")
                .allowEmptyShould(true);
    }

    /**
     * Only the outbox relay produces to Kafka (AD-4): no class but
     * {@code adapter.out.messaging.KafkaOutboxRelay} (and its nested classes) sends through a Kafka
     * template or producer, creates a producer, or constructs a {@code KafkaProducer}. Wiring a
     * template in {@code config} is not producing.
     */
    static ArchRule onlyTheRelayProduces(String root) {
        String relay = root + ".adapter.out.messaging.KafkaOutboxRelay";
        return noClasses()
                .that().resideInAPackage(root + "..")
                .and(DescribedPredicate.describe("are not the outbox relay", (JavaClass javaClass) ->
                        !javaClass.getName().equals(relay) && !javaClass.getName().startsWith(relay + "$")))
                .should().accessTargetWhere(producesToKafka())
                .as("no class but the outbox relay produces to Kafka")
                .allowEmptyShould(true);
    }

    /**
     * Resilience4j annotations ({@code @Retry}, {@code @CircuitBreaker}, {@code @Bulkhead} and the
     * rest) appear only on classes under {@code adapter.out}: on the class, a method, a constructor
     * or a field. Resilience guards the calls to other systems, nothing else.
     */
    static ArchRule resilienceAnnotationsOnlyInOutboundAdapters(String root) {
        return classes()
                .that().resideInAPackage(root + "..")
                .and().resideOutsideOfPackage(root + ".adapter.out..")
                .should(notCarryResilience4jAnnotations())
                .as("only classes under adapter.out carry Resilience4j annotations")
                .allowEmptyShould(true);
    }

    private static ArchCondition<JavaClass> notCarryResilience4jAnnotations() {
        return new ArchCondition<>("not carry Resilience4j annotations") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                report(javaClass, javaClass.getAnnotations(), "class " + javaClass.getName(), events);
                for (JavaCodeUnit codeUnit : javaClass.getCodeUnits()) {
                    report(javaClass, codeUnit.getAnnotations(), codeUnit.getFullName(), events);
                }
                for (JavaField field : javaClass.getFields()) {
                    report(javaClass, field.getAnnotations(), field.getFullName(), events);
                }
            }

            private void report(
                    JavaClass owner, Set<? extends JavaAnnotation<?>> annotations, String where,
                    ConditionEvents events) {
                for (JavaAnnotation<?> annotation : annotations) {
                    String type = annotation.getRawType().getName();
                    if (type.startsWith(RESILIENCE4J)) {
                        events.add(SimpleConditionEvent.violated(owner, where + " is annotated with @" + type));
                    }
                }
            }
        };
    }

    private static DescribedPredicate<JavaAccess<?>> producesToKafka() {
        return DescribedPredicate.describe("produces to Kafka", access -> {
            if (!(access.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target)) {
                return false;
            }
            JavaClass owner = target.getOwner();
            String name = target.getName();
            if (name.equals("<init>")) {
                return owner.isAssignableTo("org.apache.kafka.clients.producer.KafkaProducer");
            }
            boolean sends = (owner.isAssignableTo("org.springframework.kafka.core.KafkaOperations")
                            || owner.isAssignableTo("org.apache.kafka.clients.producer.Producer"))
                    && (name.startsWith("send") || name.startsWith("execute"));
            boolean creates = owner.isAssignableTo("org.springframework.kafka.core.ProducerFactory")
                    && name.startsWith("create");
            return sends || creates;
        });
    }

    /**
     * Matches calls and method or constructor references alike, so {@code Instant::now} is caught
     * as {@code Instant.now()} is. {@code System.nanoTime} measures elapsed time and is allowed.
     */
    private static DescribedPredicate<JavaAccess<?>> readsTheSystemClock() {
        return DescribedPredicate.describe("reads the system clock", access -> {
            if (!(access.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target)) {
                return false;
            }
            String owner = target.getOwner().getName();
            String name = target.getName();
            boolean constructor = name.equals("<init>");
            return switch (owner) {
                case "java.time.Clock" -> name.startsWith("system");
                case "java.time.InstantSource" -> name.equals("system");
                case "java.lang.System" -> name.equals("currentTimeMillis");
                case "java.util.Calendar" -> name.equals("getInstance");
                case "java.util.GregorianCalendar" -> constructor || name.equals("getInstance");
                case "java.util.Date" -> constructor && target.getRawParameterTypes().isEmpty();
                default -> owner.startsWith("java.time.")
                        && name.equals("now")
                        && target.getRawParameterTypes().stream()
                                .noneMatch(type -> type.getName().equals("java.time.Clock"));
            };
        });
    }

    private static ArchCondition<JavaClass> notUseFloatingPoint() {
        return new ArchCondition<>("not use float or double") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                for (JavaField field : javaClass.getFields()) {
                    report(javaClass, field.getRawType(), "field " + field.getName(), events);
                }
                for (JavaCodeUnit codeUnit : javaClass.getCodeUnits()) {
                    report(javaClass, codeUnit.getRawReturnType(),
                            "return type of " + codeUnit.getName(), events);
                    for (JavaClass parameter : codeUnit.getRawParameterTypes()) {
                        report(javaClass, parameter, "parameter of " + codeUnit.getName(), events);
                    }
                }
                // Local variables are invisible in byte code analysis; the values that feed them are not.
                for (JavaMethodCall call : javaClass.getMethodCallsFromSelf()) {
                    String what = "call to " + call.getTarget().getFullName();
                    report(javaClass, call.getTarget().getRawReturnType(), what, events);
                    for (JavaClass parameter : call.getTarget().getRawParameterTypes()) {
                        report(javaClass, parameter, what, events);
                    }
                }
                for (JavaConstructorCall call : javaClass.getConstructorCallsFromSelf()) {
                    for (JavaClass parameter : call.getTarget().getRawParameterTypes()) {
                        report(javaClass, parameter, "call to " + call.getTarget().getFullName(), events);
                    }
                }
                for (JavaFieldAccess access : javaClass.getFieldAccessesFromSelf()) {
                    report(javaClass, access.getTarget().getRawType(),
                            "access to " + access.getTarget().getFullName(), events);
                }
                // Boxed types, including type arguments such as List<Double>.
                javaClass.getDirectDependenciesFromSelf().stream()
                        .filter(dependency -> FLOATING_POINT.contains(
                                dependency.getTargetClass().getBaseComponentType().getName()))
                        .forEach(dependency -> events.add(
                                SimpleConditionEvent.violated(javaClass, dependency.getDescription())));
            }

            private void report(JavaClass owner, JavaClass type, String where, ConditionEvents events) {
                String name = type.getBaseComponentType().getName();
                if (FLOATING_POINT.contains(name)) {
                    events.add(SimpleConditionEvent.violated(
                            owner, owner.getName() + " uses " + name + " in " + where));
                }
            }
        };
    }
}
