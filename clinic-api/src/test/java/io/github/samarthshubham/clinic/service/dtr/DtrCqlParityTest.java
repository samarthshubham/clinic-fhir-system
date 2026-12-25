package io.github.samarthshubham.clinic.service.dtr;

import static io.github.samarthshubham.clinic.support.FhirClientStub.bundleOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.context.FhirContext;
import io.github.samarthshubham.clinic.client.DtrPackage;
import io.github.samarthshubham.clinic.mapper.DocumentationMapper;
import io.github.samarthshubham.clinic.service.PatientService;
import io.github.samarthshubham.clinic.support.FhirClientStub;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.hl7.fhir.r4.model.Base;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DecimalType;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Expression;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.MedicationStatement;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemComponent;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.QuestionnaireResponse.QuestionnaireResponseItemAnswerComponent;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.Type;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The CQL statements give the same answers as the FHIRPath expressions they replaced, for the
 * charts of the seeded demo patients.
 */
class DtrCqlParityTest {

  private static final String SANDRA = "seed-sandra-okafor";
  private static final String MARCUS = "seed-marcus-webb";
  private static final String TONY = "seed-tony-stark";
  private static final String GERALD = "seed-gerald-horton";

  private static final Map<String, String> MRI_VARIABLES =
      Map.of(
          "nsaids",
          "%medications.entry.resource.where(medication.text.lower()"
              + ".matches('naproxen|ibuprofen|diclofenac|meloxicam|celecoxib'))",
          "physicalTherapy",
          "%encounters.entry.resource.where(status = 'finished'"
              + " and reasonCode.text.lower().contains('physical therapy'))",
          "therapyStart",
          "iif(%nsaids.exists() and (%physicalTherapy.empty() or %nsaids.first().effective.start"
              + " <= %physicalTherapy.first().period.start), %nsaids.first().effective.start,"
              + " %physicalTherapy.first().period.start)",
          "therapyEnd",
          "%physicalTherapy.last().period.start",
          "lumbarImaging",
          "%reports.entry.resource.where(code.text.lower().contains('lumbar')).first()");
  private static final List<String> MRI_VARIABLE_ORDER =
      List.of("nsaids", "physicalTherapy", "therapyStart", "therapyEnd", "lumbarImaging");
  private static final Map<String, String> MRI_ITEMS =
      Map.of(
          "conservative-therapy-weeks",
          "iif(%therapyStart.exists() and %therapyEnd.exists(), 0.repeat(iif($this < 520, $this +"
              + " 1, {})).where(%therapyStart <= %therapyEnd - ($this.toString() + '"
              + " weeks').toQuantity()).count(), {})",
          "conservative-therapy-types",
          "%qitem.answerOption.value.where((code = 'physical-therapy' and"
              + " %physicalTherapy.exists()) or (code = 'nsaids-other-analgesics' and"
              + " %nsaids.exists()))",
          "neurological-deficit",
          "iif(%conditions.exists(), %conditions.entry.resource.where(code.coding.where(code in"
              + " ('192970008' | '6077001')).exists()).exists(), {})",
          "prior-imaging-done",
          "iif(%reports.exists(), %lumbarImaging.exists(), {})",
          "prior-imaging-date",
          "%lumbarImaging.issued");

  private final FhirClientStub fhir = new FhirClientStub();
  private final PatientService patientService = mock(PatientService.class);
  private final DtrPrepopulationService service =
      new DtrPrepopulationService(
          patientService,
          new DtrExpressionEvaluator(FhirContext.forR4Cached(), fhir.client()),
          new DtrCqlEvaluator(FhirContext.forR4Cached()));

  @Test
  void mriAnswersForSandraOkaforAreTheSameInCqlAndFhirPath() {
    givenPatient(SANDRA);
    givenQueries(
        SANDRA,
        bundleOf(condition(SANDRA, "128196005", "Lumbar radiculopathy", 42)),
        bundleOf(
            medication(SANDRA, "Ibuprofen 400mg", "stopped", 35),
            medication(SANDRA, "Naproxen 500mg", "active", 34)),
        bundleOf(
            encounter(SANDRA, "Cholecystectomy — pre-op assessment", 44),
            encounter(SANDRA, "Cholecystectomy post-op day 1", 35),
            encounter(SANDRA, "Low back pain radiating to the left leg", 34),
            encounter(SANDRA, "Physical therapy — lumbar spine", 30),
            encounter(SANDRA, "Physical therapy — lumbar spine", 23),
            encounter(SANDRA, "Post-op follow-up — wound check", 21),
            encounter(SANDRA, "Physical therapy — lumbar spine", 16),
            encounter(SANDRA, "Post-op 4-week clearance — full recovery confirmed", 7),
            encounter(SANDRA, "Physical therapy — lumbar spine", 6)),
        bundleOf(
            report(SANDRA, "X-ray lumbar spine, 2 views", 33),
            report(SANDRA, "Surgical Pathology — Gallbladder", 40)));

    QuestionnaireResponse cql = service.prepopulate(DtrFixtures.mriPackage(), SANDRA);
    QuestionnaireResponse fhirPath = service.prepopulate(mriFhirPathPackage(), SANDRA);

    assertThat(answered(cql))
        .containsEntry("conservative-therapy-weeks", "4")
        .containsEntry("prior-imaging-done", "true")
        .containsEntry("neurological-deficit", "false");
    assertThat(cql.equalsDeep(fhirPath)).as(answered(cql) + " vs " + answered(fhirPath)).isTrue();
  }

  @Test
  void mriAnswersForAPatientWithoutBackPainAreTheSameInCqlAndFhirPath() {
    givenPatient(MARCUS);
    givenQueries(
        MARCUS,
        bundleOf(
            condition(MARCUS, "59621000", "Essential hypertension", 400),
            condition(MARCUS, "55822004", "Hyperlipidemia", 180)),
        bundleOf(
            medication(MARCUS, "Lisinopril 10mg", "active", 90),
            medication(MARCUS, "Amlodipine 5mg", "active", 60),
            medication(MARCUS, "Aspirin 81mg", "active", 28)),
        bundleOf(
            encounter(MARCUS, "Initial hypertension evaluation", 90),
            encounter(MARCUS, "BP check — approaching target", 3)),
        bundleOf(report(MARCUS, "Basic Metabolic Panel", 15)));

    QuestionnaireResponse cql = service.prepopulate(DtrFixtures.mriPackage(), MARCUS);
    QuestionnaireResponse fhirPath = service.prepopulate(mriFhirPathPackage(), MARCUS);

    assertThat(answered(cql))
        .containsEntry("prior-imaging-done", "false")
        .doesNotContainKeys("conservative-therapy-weeks", "conservative-therapy-types");
    assertThat(cql.equalsDeep(fhirPath)).as(answered(cql) + " vs " + answered(fhirPath)).isTrue();
  }

  @ParameterizedTest
  @CsvSource({
    "seed-marcus-webb, , ",
    "seed-marcus-webb, 35, ",
    "seed-tony-stark, 40, ",
    "seed-tony-stark, 55, 84114007",
    "seed-tony-stark, 25, 271594007"
  })
  void echocardiogramAnswersAreTheSameInCqlAndFhirPath(
      String patientId, String ejectionFraction, String indicationCode) {
    givenPatient(patientId);
    fhir.givenSearchByUrl(
        conditionsQuery(patientId),
        indicationCode == null
            ? bundleOf(
                condition(patientId, "59621000", "Essential hypertension", 400),
                condition(patientId, "55822004", "Hyperlipidemia", 180))
            : bundleOf(
                condition(patientId, "59621000", "Essential hypertension", 400),
                condition(patientId, indicationCode, "Chart indication", 30)));
    Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers =
        ejectionFraction == null
            ? Map.of()
            : Map.of(
                "prior-echo-done",
                List.of(answerOf(new BooleanType(true))),
                "last-ejection-fraction",
                List.of(answerOf(new DecimalType(ejectionFraction))));
    DtrPackage cql = DtrFixtures.echocardiogramPackage();
    DtrPackage fhirPath = echocardiogramFhirPathPackage();

    assertThat(
            service
                .prefill(cql, patientId)
                .response()
                .equalsDeep(service.prefill(fhirPath, patientId).response()))
        .isTrue();
    assertSameState(
        service.evaluate(cql, patientId, answers), service.evaluate(fhirPath, patientId, answers));
  }

  @ParameterizedTest
  @CsvSource({
    "80, kg, 180, cm",
    "118, kg, 175, cm",
    "220, [lb_av], 70, [in_i]",
    "260, [lb_av], 175, cm",
    "80, kg, , ",
    ", , 180, cm"
  })
  void polysomnographyBodyMassIndexIsTheSameInCqlAndFhirPath(
      String weight, String weightUnit, String height, String heightUnit) {
    givenPatient(GERALD);
    Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers = new HashMap<>();
    if (weight != null) {
      answers.put("body-weight", List.of(answerOf(ucum(weight, weightUnit))));
    }
    if (height != null) {
      answers.put("body-height", List.of(answerOf(ucum(height, heightUnit))));
    }

    DtrFormState cql = service.evaluate(DtrFixtures.polysomnographyPackage(), GERALD, answers);
    DtrFormState fhirPath = service.evaluate(polysomnographyFhirPathPackage(), GERALD, answers);

    assertSameState(cql, fhirPath);
    if (weight != null && height != null) {
      assertThat(cql.calculated().get("bmi")).hasSize(1);
    }
  }

  private static DtrPackage mriFhirPathPackage() {
    DtrPackage mri = DtrFixtures.mriPackage();
    Questionnaire questionnaire = mri.questionnaire();
    for (String name : MRI_VARIABLE_ORDER) {
      questionnaire.addExtension(
          DtrPrepopulationService.VARIABLE, fhirPath(name, MRI_VARIABLES.get(name)));
    }
    MRI_ITEMS.forEach(
        (linkId, expression) ->
            replace(questionnaire, linkId, DtrPrepopulationService.INITIAL_EXPRESSION, expression));
    return mri;
  }

  private static DtrPackage echocardiogramFhirPathPackage() {
    DtrPackage echo = DtrFixtures.echocardiogramPackage();
    Questionnaire questionnaire = echo.questionnaire();
    replace(
        questionnaire,
        "indication",
        DtrPrepopulationService.INITIAL_EXPRESSION,
        "%indicationConditions.first().code.text");
    replace(
        questionnaire,
        "reduced-ejection-fraction-plan",
        DtrPrepopulationService.ENABLE_WHEN_EXPRESSION,
        "%resource.repeat(item).where(linkId = 'last-ejection-fraction').answer.value"
            + ".exists($this < 40)");
    return echo;
  }

  private static DtrPackage polysomnographyFhirPathPackage() {
    DtrPackage polysomnography = DtrFixtures.polysomnographyPackage();
    QuestionnaireItemComponent bmi = item(polysomnography.questionnaire().getItem(), "bmi");
    bmi.getExtension()
        .addAll(
            0,
            List.of(
                new Extension(
                    DtrPrepopulationService.VARIABLE,
                    fhirPath(
                        "weightKg",
                        "%resource.repeat(item).where(linkId = 'body-weight').answer.value"
                            + ".select(iif(code = '[lb_av]', value * 0.45359237, value))")),
                new Extension(
                    DtrPrepopulationService.VARIABLE,
                    fhirPath(
                        "heightM",
                        "%resource.repeat(item).where(linkId = 'body-height').answer.value"
                            + ".select(iif(code = '[in_i]', value * 0.0254, value / 100))"))));
    replace(
        polysomnography.questionnaire(),
        "bmi",
        DtrPrepopulationService.CALCULATED_EXPRESSION,
        "iif(%weightKg.exists() and %heightM.exists(), (%weightKg / (%heightM * %heightM))"
            + ".round(1), {})");
    return polysomnography;
  }

  private static void replace(
      Questionnaire questionnaire, String linkId, String url, String expression) {
    Extension extension = item(questionnaire.getItem(), linkId).getExtensionByUrl(url);
    assertThat(extension).as(linkId).isNotNull();
    extension.setValue(fhirPath(null, expression));
  }

  private static Expression fhirPath(String name, String expression) {
    return new Expression()
        .setName(name)
        .setLanguage(DtrExpressionEvaluator.FHIRPATH)
        .setExpression(expression);
  }

  private static void assertSameState(DtrFormState cql, DtrFormState fhirPath) {
    assertThat(cql.enabledByExpression()).isEqualTo(fhirPath.enabledByExpression());
    assertThat(cql.contexts()).isEqualTo(fhirPath.contexts());
    assertSameValues(cql.calculated(), fhirPath.calculated());
    assertSameValues(cql.candidates(), fhirPath.candidates());
  }

  private static void assertSameValues(
      Map<String, List<Type>> cql, Map<String, List<Type>> fhirPath) {
    assertThat(cql.keySet()).isEqualTo(fhirPath.keySet());
    cql.forEach(
        (linkId, values) -> {
          List<Type> expected = fhirPath.get(linkId);
          assertThat(values).as(linkId).hasSameSizeAs(expected);
          for (int i = 0; i < values.size(); i++) {
            assertThat(values.get(i).equalsDeep(expected.get(i)))
                .as("%s: %s vs %s", linkId, text(values.get(i)), text(expected.get(i)))
                .isTrue();
          }
        });
  }

  private static String text(Base value) {
    return DtrPrepopulationService.text(value);
  }

  private static Map<String, String> answered(QuestionnaireResponse response) {
    Map<String, String> answers = new TreeMap<>();
    DocumentationMapper.answersByLinkId(response)
        .forEach(
            (linkId, values) -> {
              if (!values.isEmpty()) {
                answers.put(linkId, text(values.getFirst().getValue()));
              }
            });
    return answers;
  }

  private void givenPatient(String patientId) {
    Patient patient = new Patient();
    patient.setId(patientId);
    when(patientService.findPatient(patientId)).thenReturn(patient);
  }

  private void givenQueries(
      String patientId, Bundle conditions, Bundle medications, Bundle encounters, Bundle reports) {
    fhir.givenSearchByUrl(conditionsQuery(patientId), conditions);
    fhir.givenSearchByUrl(
        "MedicationStatement?patient=" + patientId + "&_sort=effective&_count=100", medications);
    fhir.givenSearchByUrl("Encounter?patient=" + patientId + "&_sort=date&_count=100", encounters);
    fhir.givenSearchByUrl(
        "DiagnosticReport?patient=" + patientId + "&_sort=-issued&_count=100", reports);
  }

  private static String conditionsQuery(String patientId) {
    return "Condition?patient=" + patientId + "&clinical-status=active&_count=100";
  }

  private static LocalDate daysAgo(int days) {
    return LocalDate.now().minusDays(days);
  }

  private static Date startOfDay(int days) {
    return Date.from(daysAgo(days).atStartOfDay(ZoneId.systemDefault()).toInstant());
  }

  private static <T extends Resource> T owned(T resource, String patientId, String id) {
    resource.setId(id);
    resource.setProperty("subject", new Reference("Patient/" + patientId));
    return resource;
  }

  private static Condition condition(String patientId, String code, String text, int onsetDays) {
    Condition condition = owned(new Condition(), patientId, "condition-" + code);
    condition.setCode(
        new CodeableConcept()
            .addCoding(new Coding("http://snomed.info/sct", code, text))
            .setText(text));
    condition.setOnset(new DateTimeType(daysAgo(onsetDays).toString()));
    return condition;
  }

  private static MedicationStatement medication(
      String patientId, String name, String status, int startDays) {
    MedicationStatement medication =
        owned(new MedicationStatement(), patientId, "medication-" + startDays);
    medication.setStatus(MedicationStatement.MedicationStatementStatus.fromCode(status));
    medication.setMedication(new CodeableConcept().setText(name));
    medication.setEffective(new Period().setStart(startOfDay(startDays)));
    return medication;
  }

  private static Encounter encounter(String patientId, String reason, int days) {
    Encounter encounter = owned(new Encounter(), patientId, "encounter-" + days);
    encounter.setStatus(Encounter.EncounterStatus.FINISHED);
    encounter.addReasonCode().setText(reason);
    encounter.setPeriod(new Period().setStartElement(new DateTimeType(daysAgo(days).toString())));
    return encounter;
  }

  private static DiagnosticReport report(String patientId, String title, int issuedDays) {
    DiagnosticReport report = owned(new DiagnosticReport(), patientId, "report-" + issuedDays);
    report.setStatus(DiagnosticReport.DiagnosticReportStatus.FINAL);
    report.setCode(new CodeableConcept().setText(title));
    report.setIssued(startOfDay(issuedDays));
    return report;
  }

  private static Quantity ucum(String value, String code) {
    return new Quantity()
        .setValue(new BigDecimal(value))
        .setSystem("http://unitsofmeasure.org")
        .setCode(code)
        .setUnit(code);
  }

  private static QuestionnaireResponseItemAnswerComponent answerOf(Type value) {
    return new QuestionnaireResponseItemAnswerComponent().setValue(value);
  }

  private static QuestionnaireItemComponent item(
      List<QuestionnaireItemComponent> items, String linkId) {
    for (QuestionnaireItemComponent item : items) {
      if (item.getLinkId().equals(linkId)) {
        return item;
      }
      QuestionnaireItemComponent child = item(item.getItem(), linkId);
      if (child != null) {
        return child;
      }
    }
    return null;
  }
}
