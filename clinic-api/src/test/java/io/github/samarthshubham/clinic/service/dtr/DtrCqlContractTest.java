package io.github.samarthshubham.clinic.service.dtr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ca.uhn.fhir.context.FhirContext;
import io.github.samarthshubham.clinic.client.DtrPackage;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.hl7.fhir.r4.model.Base;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Expression;
import org.hl7.fhir.r4.model.Library;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemComponent;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DtrCqlContractTest {

  private static final Pattern DEFINE = Pattern.compile("(?m)^define \"([^\"]+)\":");
  private static final String PATIENT_ID = "seed-sandra-okafor";

  private final DtrCqlEvaluator evaluator = new DtrCqlEvaluator(FhirContext.forR4Cached());

  @ParameterizedTest
  @ValueSource(
      strings = {
        "continuous-glucose-monitor",
        "echocardiogram",
        "home-oxygen",
        "mri-lumbar-spine",
        "polysomnography"
      })
  void everyPayerLibraryStatementEvaluatesAndEveryCqlItemNamesOne(String form) {
    Questionnaire questionnaire =
        DtrFixtures.parse(
            Questionnaire.class, "terminology/questionnaires/questionnaire-" + form + ".json");
    Library library =
        DtrFixtures.parse(Library.class, "terminology/libraries/library-" + form + ".json");
    assertThat(questionnaire.getExtensionsByUrl(DtrCqlEvaluator.CQF_LIBRARY))
        .extracting(extension -> ((CanonicalType) extension.getValue()).getValue())
        .containsExactly(library.getUrl() + "|" + library.getVersion());
    List<String> statements = statements(library);
    assertThat(cqlIdentifiers(questionnaire.getItem())).isSubsetOf(statements);

    DtrPackage questionnairePackage =
        new DtrPackage(questionnaire, null, valueSets(), List.of(library));
    for (String statement : statements) {
      assertThat(evaluate(questionnairePackage, "\"" + statement + "\"", List.of()))
          .as("%s.%s", library.getName(), statement)
          .isNotNull();
    }
  }

  @Test
  void mriStatementsAnswerFromTheFirstLumbarConditionOfThePatient() {
    DtrPackage mri = DtrFixtures.mriPackage();
    List<Base> conditions =
        List.of(
            bundle(
                condition("271807003", "Cholelithiasis", "2026-09-17", PATIENT_ID),
                condition("128196005", "Lumbar radiculopathy", "2026-10-05", "someone-else"),
                condition("279039007", "Low back pain", "2026-08-18", PATIENT_ID)));

    assertThat(evaluate(mri, "MRILumbarSpinePrepopulation.\"Primary Diagnosis\"", conditions))
        .singleElement()
        .isInstanceOfSatisfying(
            StringType.class, text -> assertThat(text.getValue()).isEqualTo("Low back pain"));
    assertThat(
            evaluator.evaluate(
                mri,
                new Expression()
                    .setLanguage(DtrCqlEvaluator.CQL)
                    .setExpression("\"MRILumbarSpinePrepopulation\".\"Symptom Onset\""),
                Map.of("patient", List.of(patient()), "conditions", conditions)))
        .singleElement()
        .isInstanceOfSatisfying(
            DateTimeType.class,
            onset -> assertThat(onset.getValueAsString()).isEqualTo("2026-08-18"));
    assertThat(evaluate(mri, "Primary Diagnosis", List.of())).isEmpty();
  }

  @Test
  void anIdentifierOutsideTheReferencedLibrariesIsRejected() {
    DtrPackage mri = DtrFixtures.mriPackage();
    DtrPackage withoutLibrary = new DtrPackage(mri.questionnaire(), null, List.of(), List.of());

    assertThatThrownBy(() -> evaluate(mri, "OtherLibrary.\"Primary Diagnosis\"", List.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> evaluate(withoutLibrary, "Primary Diagnosis", List.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> evaluate(mri, "Missing Statement", List.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void cqlNeedsTheLaunchPatientAndSupportedDataRequirements() {
    DtrPackage mri = DtrFixtures.mriPackage();
    Library observations = mri.libraries().getFirst().copy();
    observations.addDataRequirement().setType("Observation");
    DtrPackage withObservations =
        new DtrPackage(mri.questionnaire(), null, List.of(), List.of(observations));
    Expression primaryDiagnosis =
        new Expression()
            .setLanguage(DtrCqlEvaluator.CQL_IDENTIFIER)
            .setExpression("Primary Diagnosis");

    assertThatThrownBy(() -> evaluator.evaluate(mri, primaryDiagnosis, Map.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> evaluate(withObservations, "Primary Diagnosis", List.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private List<Base> evaluate(
      DtrPackage questionnairePackage, String identifier, List<Base> conditions) {
    return evaluator.evaluate(
        questionnairePackage,
        new Expression().setLanguage(DtrCqlEvaluator.CQL_IDENTIFIER).setExpression(identifier),
        Map.of("patient", List.of(patient()), "conditions", conditions));
  }

  private static Patient patient() {
    Patient patient = new Patient();
    patient.setId(PATIENT_ID);
    return patient;
  }

  private static List<String> statements(Library library) {
    Matcher define =
        DEFINE.matcher(new String(library.getContentFirstRep().getData(), StandardCharsets.UTF_8));
    List<String> statements = new ArrayList<>();
    while (define.find()) {
      statements.add(define.group(1));
    }
    return statements;
  }

  private static List<String> cqlIdentifiers(List<QuestionnaireItemComponent> items) {
    List<String> identifiers = new ArrayList<>();
    for (QuestionnaireItemComponent item : items) {
      if (item.getExtensionByUrl(DtrPrepopulationService.INITIAL_EXPRESSION) != null
          && item.getExtensionByUrl(DtrPrepopulationService.INITIAL_EXPRESSION).getValue()
              instanceof Expression expression
          && DtrCqlEvaluator.isCql(expression)) {
        identifiers.add(
            expression.getExpression().replaceFirst("^\"[^\"]+\"\\.", "").replace("\"", ""));
      }
      identifiers.addAll(cqlIdentifiers(item.getItem()));
    }
    return identifiers;
  }

  private static List<ValueSet> valueSets() {
    return List.of(
        DtrFixtures.parse(ValueSet.class, "terminology/valuesets/valueset-diabetes-types.json"),
        DtrFixtures.parse(
            ValueSet.class, "terminology/valuesets/valueset-echocardiogram-indications.json"),
        DtrFixtures.parse(
            ValueSet.class, "terminology/valuesets/valueset-lumbar-spine-indications.json"),
        DtrFixtures.parse(
            ValueSet.class, "terminology/valuesets/valueset-sleep-study-comorbidities.json"));
  }

  private static Bundle bundle(Condition... conditions) {
    Bundle bundle = new Bundle();
    for (Condition condition : conditions) {
      bundle.addEntry().setResource(condition);
    }
    return bundle;
  }

  private static Condition condition(String code, String text, String onset, String patientId) {
    Condition condition = new Condition();
    condition.setId("condition-" + code);
    condition.setSubject(new Reference("Patient/" + patientId));
    condition.setCode(
        new CodeableConcept()
            .addCoding(new Coding("http://snomed.info/sct", code, null))
            .setText(text));
    condition.setOnset(new DateTimeType(onset));
    return condition;
  }
}
