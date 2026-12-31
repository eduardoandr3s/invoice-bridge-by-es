package es.invoicebridge;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import jakarta.persistence.Entity;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.repository.Repository;
import org.springframework.web.bind.annotation.RestController;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

class ArchitectureTest {
    private static final String ROOT = "es.invoicebridge.";
    private static final Map<String, List<String>> DEPENDENCIES = Map.of(
            "companies", List.of("operations", "security"),
            "customers", List.of("companies", "operations", "security"),
            "invoices", List.of("customers", "integrations", "operations", "security"),
            "integrations", List.of(),
            "operations", List.of("security"),
            "security", List.of()
    );
    private static JavaClasses production;

    @BeforeAll
    static void importApplication() {
        production = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackagesOf(InvoiceBridge.class);
    }

    @Test
    void modulesUseOnlyTheirOwnCodeAndDeclaredContracts() {
        DEPENDENCIES.forEach((module, dependencies) -> {
            String own = ROOT + module + "..";
            var allowed = new ArrayList<>(List.of(own));
            dependencies.forEach(target -> allowed.add(ROOT + target + ".api.."));
            classes().that().resideInAPackage(own)
                    .should().onlyDependOnClassesThat(
                            resideOutsideOfPackage(ROOT + ".").or(resideInAnyPackage(allowed.toArray(String[]::new))))
                    .check(production);
            noClasses().that().resideOutsideOfPackage(own)
                    .should().dependOnClassesThat().resideInAPackage(ROOT + module + ".internal..")
                    .check(production);
        });
    }

    @Test
    void modulesAreAcyclic() {
        slices().matching(ROOT + "(*)..").should().beFreeOfCycles().check(production);
    }

    @Test
    void contractsKeepPersistencePrivate() {
        noClasses().that().resideInAPackage("..api..")
                .should().dependOnClassesThat().resideInAnyPackage("..internal..", "jakarta.persistence..")
                .check(production);
        classes().that().areAnnotatedWith(Entity.class)
                .should().resideInAPackage("..internal..").check(production);
    }

    @Test
    void onlyIntegrationsCallsProvidersOverHttp() {
        noClasses().that().resideOutsideOfPackage(ROOT + "integrations.internal..")
                .should().dependOnClassesThat().resideInAPackage("java.net.http..")
                .check(production);
    }

    @Test
    void controllersDelegatePersistence() {
        noClasses().that().areAnnotatedWith(RestController.class)
                .should().dependOnClassesThat().areAssignableTo(Repository.class)
                .check(production);
    }
}
