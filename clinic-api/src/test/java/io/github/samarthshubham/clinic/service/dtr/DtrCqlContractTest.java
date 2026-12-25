package io.github.samarthshubham.clinic.service.dtr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ca.uhn.fhir.context.FhirContext;
import io.github.samarthshubham.clinic.client.DtrPackage;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.hl7.fhir.r4.model.Base;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DecimalType;
import org.hl7.fhir.r4.model.Expression;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.Library;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemComponent;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
  void everyCqlExpressionOfAFormNamesALibraryStatementAndEvaluatesOnAnEmptyChart(String form) {
    Questionnaire questionnaire =
        DtrFixtures.parse(
            Questionnaire.class, "terminology/questionnaires/questionnaire-" + form + ".json");
    Library library =
        DtrFixtures.parse(Library.class, "terminology/libraries/library-" + form + ".json");
    assertThat(questionnaire.getExtensionsByUrl(DtrCqlEvaluator.CQF_LIBRARY))
        .extracting(extension -> ((CanonicalType) extension.getValue()).getValue())
        .containsExactly(library.getUrl() + "|" + library.getVersion());
    assertThat(library.getDataRequirement()).isNotEmpty();
    List<Expression> expressions = cqlExpressions(questionnaire);
    assertThat(expressions)
        .extracting(DtrCqlContractTest::statementName)
        .isSubsetOf(statements(library));

    DtrPackage questionnairePackage =
        new DtrPackage(questionnaire, null, valueSets(), List.of(library));
    Map<String, List<Base>> emptyChart = new HashMap<>();
    emptyChart.put("patient", List.of(patient()));
    emptyChart.put("resource", List.of(new QuestionnaireResponse()));
    questionnaire.getExtensionsByUrl(DtrPrepopulationService.VARIABLE).stream()
        .map(variable -> (Expression) variable.getValue())
        .filter(variable -> DtrExpressionEvaluator.FHIR_QUERY.equals(variable.getLanguage()))
        .forEach(variable -> emptyChart.put(variable.getName(), List.of(new Bundle())));
    for (Expression expression : expressions) {
      assertThat(evaluator.evaluate(questionnairePackage, expression, emptyChart))
          .as(expression.getExpression())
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
    assertThat(evaluate(mri, "Primary Diagnosis", List.of(new Bundle()))).isEmpty();
  }

  @Test
  void anIdentifierOutsideTheReferencedLibrariesIsRejected() {
    DtrPackage mri = DtrFixtures.mriPackage();
    DtrPackage withoutLibrary = new DtrPackage(mri.questionnaire(), null, List.of(), List.of());

    assertThatThrownBy(() -> evaluate(mri, "OtherLibrary.\"Primary Diagnosis\"", List.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> evaluate(withoutLibrary, "Primary Diagnosis", List.of(new Bundle())))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> evaluate(mri, "Missing Statement", List.of(new Bundle())))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void cqlNeedsTheLaunchPatient() {
    Expression primaryDiagnosis =
        new Expression()
            .setLanguage(DtrCqlEvaluator.CQL_IDENTIFIER)
            .setExpression("Primary Diagnosis");

    assertThatThrownBy(
            () -> evaluator.evaluate(DtrFixtures.mriPackage(), primaryDiagnosis, Map.of()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("CQL needs a launch patient");
  }

  @Test
  void aStatementReadsOnlyDeclaredDataThatAFormQueryFetched() {
    DtrPackage mri = DtrFixtures.mriPackage();
    Library undeclared = mri.libraries().getFirst().copy();
    undeclared
        .getDataRequirement()
        .removeIf(requirement -> "Encounter".equals(requirement.getType()));
    DtrPackage withoutEncounters =
        new DtrPackage(mri.questionnaire(), null, List.of(), List.of(undeclared));
    DtrPackage polysomnography = DtrFixtures.polysomnographyPackage();

    assertThatThrownBy(() -> evaluate(withoutEncounters, "Therapy End", List.of(new Bundle())))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Unsupported CQL data requirement Encounter");
    assertThat(evaluate(withoutEncounters, "Primary Diagnosis", List.of(new Bundle()))).isEmpty();
    assertThatThrownBy(() -> evaluate(polysomnography, "Comorbidities", List.of(new Bundle())))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Unsupported CQL data requirement Condition");
  }

  @Test
  void aStatementWhoseQueryFailedIsNotEvaluated() {
    assertThatThrownBy(() -> evaluate(DtrFixtures.mriPackage(), "Neurological Deficit", List.of()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("CQL data for Condition is unavailable");
  }

  @Test
  void aLibraryWithoutCompiledElmIsNotEvaluated() {
    DtrPackage mri = DtrFixtures.mriPackage();
    Library cqlOnly = mri.libraries().getFirst().copy();
    cqlOnly
        .getContent()
        .removeIf(content -> DtrCqlEvaluator.ELM_JSON.equals(content.getContentType()));
    DtrPackage withoutElm = new DtrPackage(mri.questionnaire(), null, List.of(), List.of(cqlOnly));

    assertThatThrownBy(() -> evaluate(withoutElm, "Primary Diagnosis", List.of(new Bundle())))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("CQL Library has no compiled ELM");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "{\"type\":\"ExpressionRef\",\"libraryName\":\"Common\",\"name\":\"Conditions\"}"
            + "|CQL statements from other libraries are not supported",
        "{\"type\":\"Retrieve\",\"dataType\":\"{urn:example:model}Claim\"}"
            + "|Unsupported CQL data type {urn:example:model}Claim",
        "not json|CQL Library ELM is not JSON"
      })
  void elmThatCannotBeCheckedIsNotEvaluated(String expression, String message) {
    DtrPackage mri = DtrFixtures.mriPackage();
    Library library = mri.libraries().getFirst().copy();
    String elm =
        expression.startsWith("{")
            ? "{\"library\":{\"statements\":{\"def\":[{\"name\":\"Primary Diagnosis\","
                + "\"expression\":"
                + expression
                + "}]}}}"
            : expression;
    library.getContent().stream()
        .filter(content -> DtrCqlEvaluator.ELM_JSON.equals(content.getContentType()))
        .forEach(content -> content.setData(elm.getBytes(StandardCharsets.UTF_8)));
    DtrPackage crafted = new DtrPackage(mri.questionnaire(), null, List.of(), List.of(library));

    assertThatThrownBy(() -> evaluate(crafted, "Primary Diagnosis", List.of(new Bundle())))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage(message);
  }

  @Test
  void theAnswersSoFarReachTheLibraryAsItsQuestionnaireResponseParameter() {
    DtrPackage echo = DtrFixtures.echocardiogramPackage();
    QuestionnaireResponse response = new QuestionnaireResponse();
    response
        .addItem()
        .setLinkId("prior-echocardiogram")
        .addItem()
        .setLinkId("last-ejection-fraction")
        .addAnswer()
        .setValue(new DecimalType("35"));
    Expression reduced =
        new Expression()
            .setLanguage(DtrCqlEvaluator.CQL)
            .setExpression("\"EchocardiogramPrepopulation\".\"Reduced Ejection Fraction\"");

    assertThat(
            evaluator.evaluate(
                echo,
                reduced,
                Map.of("patient", List.of(patient()), "resource", List.of(response))))
        .singleElement()
        .isInstanceOfSatisfying(
            BooleanType.class, flag -> assertThat(flag.booleanValue()).isTrue());
    assertThat(evaluator.evaluate(echo, reduced, Map.of("patient", List.of(patient()))))
        .singleElement()
        .isInstanceOfSatisfying(
            BooleanType.class, flag -> assertThat(flag.booleanValue()).isFalse());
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

  private static List<Expression> cqlExpressions(Questionnaire questionnaire) {
    List<Expression> expressions = new ArrayList<>();
    collectCql(questionnaire.getExtension(), expressions);
    questionnaire.getItem().forEach(item -> collectCql(item, expressions));
    return expressions;
  }

  private static void collectCql(QuestionnaireItemComponent item, List<Expression> expressions) {
    collectCql(item.getExtension(), expressions);
    item.getItem().forEach(child -> collectCql(child, expressions));
  }

  private static void collectCql(List<Extension> extensions, List<Expression> expressions) {
    for (Extension extension : extensions) {
      if (extension.getValue() instanceof Expression expression
          && DtrCqlEvaluator.isCql(expression)) {
        expressions.add(expression);
      }
      collectCql(extension.getExtension(), expressions);
    }
  }

  private static String statementName(Expression expression) {
    return expression.getExpression().replaceFirst("^\"[^\"]+\"\\.", "").replace("\"", "");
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
