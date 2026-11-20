package com.percyvalmasuku.txagg.query;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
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
import java.util.Map;
import java.util.Set;

/**
 * The layering rules of the architecture spine (AD-13), written against a root package so the same
 * rules can be evaluated on the service and on the violating fixtures under {@code archfixture}.
 * Services share no code (AD-1), so each service carries its own copy.
 */
final class ArchitectureRules {

    private static final String CONTRACTS = "com.percyvalmasuku.txagg.contracts..";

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
                // Narrowed to rest -> persistence by readEndpointsAreTheOnlyInboundUserOfOutbound.
                .whereLayer("adapter.out").mayOnlyBeAccessedByLayers("config", "adapter.in")
                .whereLayer("config").mayNotBeAccessedByAnyLayer()
                .whereLayer("contracts")
                .mayOnlyBeAccessedByLayers("adapter.in", "adapter.out", "config");
    }

    /**
     * The dotted arrow of the diagram, for query-api only: a read endpoint in {@code adapter.in.rest}
     * may call a query class in {@code adapter.out.persistence} directly. No other inbound adapter
     * may depend on an outbound one. That the endpoint is a read, not a write, is for code review:
     * writes go through {@code application}.
     */
    static ArchRule readEndpointsAreTheOnlyInboundUserOfOutbound(String root) {
        String rest = root + ".adapter.in.rest";
        String outbound = root + ".adapter.out";
        String persistence = root + ".adapter.out.persistence";
        ArchCondition<JavaClass> condition = new ArchCondition<>(
                "depend on adapter.out only from adapter.in.rest, and only on adapter.out.persistence") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                boolean fromRest = inPackage(javaClass, rest);
                javaClass.getDirectDependenciesFromSelf().stream()
                        .filter(dependency -> inPackage(dependency.getTargetClass(), outbound))
                        .filter(dependency -> !(fromRest && inPackage(dependency.getTargetClass(), persistence)))
                        .forEach(dependency -> events.add(
                                SimpleConditionEvent.violated(javaClass, dependency.getDescription())));
            }
        };
        return classes()
                .that().resideInAPackage(root + ".adapter.in..")
                .should(condition)
                .as("only adapter.in.rest may depend on adapter.out, and only on adapter.out.persistence")
                .allowEmptyShould(true);
    }

    private static boolean inPackage(JavaClass javaClass, String packageName) {
        String name = javaClass.getPackageName();
        return name.equals(packageName) || name.startsWith(packageName + ".");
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

    /** No Spring Web, Spring Kafka, JDBC, JPA or Resilience4j in {@code domain} and {@code application}. */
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
                        "io.github.resilience4j..")
                .as("domain and application use no Spring Web, Spring Kafka, JDBC, JPA or Resilience4j")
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
     * Every change to a read-model transaction and to the daily rollups goes through the one use
     * case (AD-9): no class outside {@code application} calls {@code ReadModelStore.insert} or
     * {@code update}, or {@code DailyRollupStore.add}. The classes implementing the stores are
     * exempt; reading with {@code lock} is not a write.
     */
    static ArchRule onlyApplicationWritesTheReadModel(String root) {
        Map<String, Set<String>> writes = Map.of(
                root + ".application.ReadModelStore", Set.of("insert", "update"),
                root + ".application.DailyRollupStore", Set.of("add"));
        return noClasses()
                .that().resideInAPackage(root + "..")
                .and().resideOutsideOfPackage(root + ".application..")
                .and(DescribedPredicate.describe("do not implement a store of the read model",
                        (JavaClass javaClass) -> writes.keySet().stream().noneMatch(javaClass::isAssignableTo)))
                .should().accessTargetWhere(DescribedPredicate.describe("writes the read model", access ->
                        access.getTarget() instanceof AccessTarget.CodeUnitAccessTarget target
                                && writes.entrySet().stream().anyMatch(store ->
                                        target.getOwner().isAssignableTo(store.getKey())
                                                && store.getValue().contains(target.getName()))))
                .as("no class outside application writes the read model or its rollups")
                .allowEmptyShould(true);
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
