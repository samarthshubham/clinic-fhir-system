package io.github.samarthshubham.clinic.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.Arrays;
import java.util.stream.Stream;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@AnalyzeClasses(
    packages = "io.github.samarthshubham.clinic",
    importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  @ArchTest
  static final ArchRule controllersAndDtosDoNotDependOnFhirTypes =
      noClasses()
          .that()
          .resideInAnyPackage("..controller..", "..dto..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("org.hl7.fhir..");

  @ArchTest
  static final ArchRule onlyInteropMayExposeFhirControllerRoutes =
      classes()
          .that()
          .areAnnotatedWith(RestController.class)
          .and()
          .resideOutsideOfPackage("..interop..")
          .should(
              new ArchCondition<>("expose only non-FHIR routes") {
                @Override
                public void check(JavaClass controller, ConditionEvents events) {
                  boolean exposesFhir =
                      Stream.concat(
                              controller.getAnnotations().stream(),
                              controller.getMethods().stream()
                                  .flatMap(method -> method.getAnnotations().stream()))
                          .anyMatch(ArchitectureTest::isFhirMapping);
                  events.add(
                      new SimpleConditionEvent(
                          controller,
                          !exposesFhir,
                          controller.getName() + " exposes a FHIR route"));
                }
              });

  private static boolean isFhirMapping(JavaAnnotation<?> annotation) {
    if (!annotation.getRawType().isEquivalentTo(RequestMapping.class)
        && !annotation.getRawType().isAnnotatedWith(RequestMapping.class)) {
      return false;
    }
    return Stream.of("path", "value", "produces", "consumes")
        .map(key -> annotation.getProperties().get(key))
        .filter(String[].class::isInstance)
        .map(String[].class::cast)
        .flatMap(Arrays::stream)
        .anyMatch(
            value ->
                "/fhir".equals(value)
                    || value.startsWith("/fhir/")
                    || value.startsWith("application/fhir+"));
  }
}
