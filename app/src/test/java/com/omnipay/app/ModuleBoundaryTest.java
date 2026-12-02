package com.omnipay.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Enforces the module boundaries from spec section 12. */
class ModuleBoundaryTest {

    private static final List<String> MODULES = List.of("ledger", "payments", "identity", "kyc", "risk");

    private static JavaClasses classes;

    @BeforeAll
    static void importProductionClasses() {
        classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.omnipay");
    }

    @Test
    void nothingOutsideAModuleTouchesItsInternals() {
        for (String module : MODULES) {
            noClasses()
                    .that().resideOutsideOfPackage("com.omnipay." + module + "..")
                    .should().dependOnClassesThat()
                    .resideInAPackage("com.omnipay." + module + ".internal..")
                    .allowEmptyShould(true)
                    .check(classes);
        }
    }

    @Test
    void modulesOnlyShareTheKernelAndNotEachOther() {
        for (String module : MODULES) {
            String[] others = MODULES.stream()
                    .filter(m -> !m.equals(module))
                    .map(m -> "com.omnipay." + m + "..")
                    .toArray(String[]::new);
            noClasses()
                    .that().resideInAPackage("com.omnipay." + module + "..")
                    .should().dependOnClassesThat().resideInAnyPackage(others)
                    .allowEmptyShould(true)
                    .check(classes);
        }
    }

    @Test
    void sharedKernelDependsOnNothingInTheProduct() {
        noClasses()
                .that().resideInAPackage("com.omnipay.shared..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.omnipay.ledger..", "com.omnipay.payments..", "com.omnipay.identity..",
                        "com.omnipay.kyc..", "com.omnipay.risk..", "com.omnipay.app..")
                .allowEmptyShould(true)
                .check(classes);
    }

    @Test
    void sharedKernelHasNoFrameworkDependencies() {
        noClasses()
                .that().resideInAPackage("com.omnipay.shared..")
                .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "jakarta..")
                .allowEmptyShould(true)
                .check(classes);
    }
}
