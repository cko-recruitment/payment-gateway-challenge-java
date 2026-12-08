package com.example.gateway.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.example.gateway.domain.Payment;
import com.example.gateway.repository.PaymentRepository;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Structural enforcement of INV-1 (PCI exposure) and of the read-path isolation rule.
 *
 * <p>The rules are executed as plain JUnit tests via {@link ClassFileImporter} so that this class
 * never depends on the ArchUnit JUnit engine's class caching.
 */
class ArchitectureTest {

    private static final List<String> PCI_FIELD_NAMES = List.of("cardNumber", "cvv");

    private static final JavaClasses PROJECT_CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.example.gateway");

    @Test
    void domainAndServiceDoNotReferencePciTypes() {
        ArchCondition<JavaClass> mustNotDeclarePciFields =
                new ArchCondition<>("not declare cardNumber or cvv fields") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        for (JavaField field : javaClass.getAllFields()) {
                            if (PCI_FIELD_NAMES.contains(field.getName())) {
                                events.add(SimpleConditionEvent.violated(field,
                                        javaClass.getName() + " declares PCI field '" + field.getName() + "'"));
                            }
                        }
                    }
                };

        ArchRule noDeclaredPciFields = classes()
                .that().resideInAnyPackage("..domain..", "..service..")
                .should(mustNotDeclarePciFields)
                .because("INV-1: PCI fields must not physically exist outside the processor boundary");
        noDeclaredPciFields.check(PROJECT_CLASSES);

        ArchCondition<JavaClass> mustNotDependOnPciTypes =
                new ArchCondition<>("not depend on types carrying cardNumber or cvv") {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        for (Dependency dependency : javaClass.getDirectDependenciesFromSelf()) {
                            JavaClass target = dependency.getTargetClass();
                            boolean carriesPciData = target.getAllFields().stream()
                                    .anyMatch(field -> PCI_FIELD_NAMES.contains(field.getName()));
                            if (carriesPciData) {
                                events.add(SimpleConditionEvent.violated(dependency,
                                        javaClass.getName() + " depends on PCI type " + target.getName()));
                            }
                        }
                    }
                };

        // Deliberately scoped to ..domain..: SPEC 4 and SPEC 7 require the PCI-bearing request DTO
        // to be passed *through* PaymentCommandService and read by PaymentRequestValidator. Extending
        // this dependency rule to ..service.. would contradict the documented write path, so the
        // service layer is guarded by the field-declaration rule above instead.
        ArchRule domainMustNotDependOnPciTypes = classes()
                .that().resideInAPackage("..domain..")
                .should(mustNotDependOnPciTypes)
                .because("INV-1: the domain model is PCI-FORBIDDEN");
        domainMustNotDependOnPciTypes.check(PROJECT_CLASSES);
    }

    @Test
    void queryServiceMustNotDependOnProcessorIdempotencyOrRouting() {
        // Charter 8.5: the read path must not pull in write-path collaborators. This rule is the
        // structural counterpart of "PaymentQueryService takes PaymentRepository only"; a future
        // refactor that starts calling the processor from the read path fails here, not in review.
        ArchRule queryPathIsIsolated = noClasses()
                .that().resideInAPackage("..service.query..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "..routing..",
                        "..processor..",
                        "..service.idempotency..")
                .because("the read path must not depend on processor, idempotency or routing")
                .allowEmptyShould(true);
        queryPathIsIsolated.check(PROJECT_CLASSES);
    }

    @Test
    void queryServiceMustNotCallPaymentRepositorySave() {
        // Rule is declared now and becomes substantive in Slice 9, when PaymentQueryService exists.
        // allowEmptyShould(true) is required (not a weakening): ArchUnit otherwise fails the rule while
        // the ..service.query.. candidate set is legitimately empty - SLICES.md Slice 2 states the rule
        // passes here *because* it matches nothing, and starts enforcing the moment Slice 9 lands.
        ArchRule queryPathIsReadOnly = noClasses()
                .that().resideInAPackage("..service.query..")
                .should().callMethod(PaymentRepository.class, "save", Payment.class)
                .because("the read path must stay free of side effects")
                .allowEmptyShould(true);
        queryPathIsReadOnly.check(PROJECT_CLASSES);
    }
}
