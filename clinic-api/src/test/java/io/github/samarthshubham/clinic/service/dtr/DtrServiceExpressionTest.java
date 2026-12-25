package io.github.samarthshubham.clinic.service.dtr;

import static io.github.samarthshubham.clinic.support.FhirClientStub.bundleOf;
import static io.github.samarthshubham.clinic.support.GoldenFhir.assertMatchesGolden;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.context.FhirContext;
import io.github.samarthshubham.clinic.client.DtrClient;
import io.github.samarthshubham.clinic.client.DtrPackage;
import io.github.samarthshubham.clinic.dto.DocumentationAttachment;
import io.github.samarthshubham.clinic.dto.DocumentationContext;
import io.github.samarthshubham.clinic.dto.DocumentationItem;
import io.github.samarthshubham.clinic.dto.DocumentationItemAnswers;
import io.github.samarthshubham.clinic.dto.DocumentationOption;
import io.github.samarthshubham.clinic.dto.DocumentationQuantity;
import io.github.samarthshubham.clinic.dto.DocumentationReference;
import io.github.samarthshubham.clinic.dto.DocumentationRequest;
import io.github.samarthshubham.clinic.dto.DocumentationResponse;
import io.github.samarthshubham.clinic.dto.DocumentationValue;
import io.github.samarthshubham.clinic.exception.DocumentationValidationException;
import io.github.samarthshubham.clinic.mapper.DocumentationMapper;
import io.github.samarthshubham.clinic.service.CrdService;
import io.github.samarthshubham.clinic.service.PatientService;
import io.github.samarthshubham.clinic.service.ServiceRequestService;
import io.github.samarthshubham.clinic.support.FhirClientStub;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.QuestionnaireResponse.QuestionnaireResponseItemAnswerComponent;
import org.hl7.fhir.r4.model.QuestionnaireResponse.QuestionnaireResponseItemComponent;
import org.hl7.fhir.r4.model.QuestionnaireResponse.QuestionnaireResponseStatus;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.hl7.fhir.r4.model.Signature;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The order documentation endpoints with the form expressions evaluated against a chart. */
class DtrServiceExpressionTest {

  private static final String ORDER_ID = "echo-aisha-chen";
  private static final String PATIENT_ID = "seed-aisha-chen";
  private static final String CLINICIAN = "pr-anika-patel";
  private static final String CONDITIONS =
      "Condition?patient=" + PATIENT_ID + "&clinical-status=active&_count=100";
  private static final String ECHO =
      "http://praxishealthplan.example/fhir/Questionnaire/echocardiogram";
  private static final String DTR_ANSWERS =
      "http://praxishealthplan.example/fhir/CodeSystem/dtr-answers";
  private static final String UCUM = "http://unitsofmeasure.org";
  private static final String PDF = "%PDF-1.4\n% echocardiogram report\n";

  private final FhirClientStub fhir = new FhirClientStub();
  private final ServiceRequestService serviceRequestService = mock(ServiceRequestService.class);
  private final CrdService crdService = mock(CrdService.class);
  private final DtrClient dtrClient = mock(DtrClient.class);
  private final PatientService patientService = mock(PatientService.class);
  private final DtrService service =
      new DtrService(
          fhir.client(),
          serviceRequestService,
          crdService,
          dtrClient,
          new DtrPrepopulationService(
              patientService,
              new DtrExpressionEvaluator(FhirContext.forR4Cached(), fhir.client()),
              new DtrCqlEvaluator(FhirContext.forR4Cached())),
          new DocumentationMapper(),
          Clock.fixed(Instant.parse("2026-12-24T09:30:00Z"), ZoneOffset.UTC));

  private DtrPackage questionnairePackage = DtrFixtures.echocardiogramPackage();

  @BeforeEach
  void givenAishasEchocardiogramOrder() {
    ServiceRequest order = new ServiceRequest();
    order.setId("ServiceRequest/" + ORDER_ID);
    order.setSubject(new Reference("Patient/" + PATIENT_ID));
    when(serviceRequestService.findServiceRequest(ORDER_ID)).thenReturn(order);
    Coverage coverage = new Coverage();
    coverage.setId("Coverage/coverage-aisha-chen");
    when(crdService.activeCoverageWithPayer(PATIENT_ID)).thenReturn(coverage);
    when(dtrClient.questionnairePackage(any(), any()))
        .thenAnswer(invocation -> Optional.of(questionnairePackage));
    Patient patient = new Patient();
    patient.setId("Patient/" + PATIENT_ID);
    patient.setBirthDateElement(new DateType("1968-04-11"));
    when(patientService.findPatient(PATIENT_ID)).thenReturn(patient);
    fhir.givenSearchByUrl(CONDITIONS, bundleOf(condition("84114007", "Heart failure")));
  }

  @Test
  void theFormCarriesItsExpressionResultsAndRenderingElements() {
    DocumentationResponse form = service.getDocumentation(ORDER_ID);

    assertThat(form.signatureRequired()).isTrue();
    assertThat(form.signedAt()).isNull();
    DocumentationItem instructions = form.items().getFirst();
    assertThat(instructions.textXhtml()).contains("<b>transthoracic</b>");
    DocumentationItem indication = item(form, "indication");
    assertThat(indication.prefix()).isEqualTo("1");
    assertThat(indication.context())
        .containsExactly(
            new DocumentationContext("Indications on the chart", List.of("Heart failure")));
    assertThat(indication.answers().getFirst().value().valueString()).isEqualTo("Heart failure");
    DocumentationItem chartDiagnosis = item(form, "indication-condition");
    assertThat(chartDiagnosis.referenceResources()).containsExactly("Condition");
    assertThat(chartDiagnosis.options())
        .extracting(option -> option.value().valueReference())
        .containsExactly(
            new DocumentationReference("Condition/condition-84114007", "Heart failure"));
    DocumentationItem found = item(form, "chart-indication-found");
    assertThat(found.hidden()).isTrue();
    assertThat(found.calculated()).isTrue();
    assertThat(found.readOnly()).isTrue();
    assertThat(found.answers().getFirst().value().valueBoolean()).isTrue();
    assertThat(item(form, "current-symptoms").options())
        .filteredOn(DocumentationOption::exclusive)
        .extracting(option -> option.value().valueCoding().code())
        .containsExactly("no-current-symptoms");
    assertThat(item(form, "prior-echo-report").mimeTypes()).containsExactly("application/pdf");
    assertThat(item(form, "reduced-ejection-fraction-plan").enabledByExpression()).isFalse();
    DocumentationItem network = item(form, "review-network");
    assertThat(network.readOnly()).isTrue();
    assertThat(network.answers().getFirst().value().valueReference())
        .isEqualTo(
            new DocumentationReference(
                "http://praxishealthplan.example/fhir/Organization/praxis-standard-network",
                "Praxis Standard Network"));
    assertThat(fhir.created()).isEmpty();
  }

  @Test
  void evaluateAppliesTheAnswersWithoutSavingThem() {
    DocumentationResponse form =
        service.evaluateDocumentation(
            ORDER_ID,
            request(
                answers("prior-echo-done", bool(true)),
                answers("last-ejection-fraction", decimal("35"))),
            CLINICIAN);

    assertThat(item(form, "reduced-ejection-fraction-plan").enabledByExpression()).isTrue();
    assertThat(item(form, "last-ejection-fraction").answers()).hasSize(1);
    assertThat(form.questionnaireResponseId()).isNull();
    assertThat(fhir.created()).isEmpty();
    assertThat(fhir.updated()).isEmpty();
  }

  @Test
  void completingTheFormNeedsTheClinicianSignature() {
    assertThatThrownBy(
            () -> service.completeDocumentation(ORDER_ID, requiredAnswers(false), CLINICIAN))
        .isInstanceOf(DocumentationValidationException.class)
        .hasMessage(
            "This documentation needs your signature: confirm that you sign it to complete it");
    assertThat(fhir.created()).isEmpty();
  }

  @Test
  void aSignedFormIsCompletedWithEveryNewAnswerType() {
    List<DocumentationItemAnswers> answers = new ArrayList<>(requiredAnswers(true).answers());
    answers.set(2, answers("prior-echo-done", bool(true)));
    answers.add(
        answers(
            "indication-condition",
            DocumentationValue.of(
                new DocumentationReference("Condition/condition-84114007", "Heart failure"))));
    answers.add(
        answers(
            "current-symptoms",
            coding(DTR_ANSWERS, "dyspnea-on-exertion"),
            coding(DTR_ANSWERS, "palpitations")));
    answers.add(answers("prior-echo-date", date("2025-06-10")));
    answers.add(
        answers(
            "prior-echo-report",
            DocumentationValue.of(
                new DocumentationAttachment(
                    "application/pdf",
                    Base64.getEncoder().encodeToString(PDF.getBytes(StandardCharsets.UTF_8)),
                    "echo-2025-06-10.pdf",
                    null))));
    answers.add(answers("last-ejection-fraction", decimal("35")));
    answers.add(
        answers("reduced-ejection-fraction-plan", text("Started sacubitril-valsartan in July")));

    DocumentationResponse form =
        service.completeDocumentation(ORDER_ID, new DocumentationRequest(answers, true), CLINICIAN);

    QuestionnaireResponse saved = fhir.stored(QuestionnaireResponse.class, "1");
    assertMatchesGolden(saved, "dtr/qr-echocardiogram-completed.json");
    Signature signature =
        (Signature) saved.getExtensionByUrl(DocumentationMapper.RESPONSE_SIGNATURE).getValue();
    assertThat(signature.getWho().getReference()).isEqualTo("Practitioner/" + CLINICIAN);
    assertThat(signature.getTypeFirstRep().getCode()).isEqualTo("1.2.840.10065.1.12.1.1");
    assertThat(form.signedAt()).isEqualTo("2026-12-24T09:30:00+00:00");
    assertThat(form.status()).isEqualTo("completed");
    assertThat(DocumentationMapper.origin(answer(saved, "chart-indication-found")))
        .isEqualTo("auto-client");
    assertThat(answer(saved, "prior-echo-report").getValueAttachment().getSize())
        .isEqualTo(PDF.length());
  }

  @Test
  void aReferenceAnswerMustBeOneTheFormOffers() {
    assertThatThrownBy(
            () ->
                service.saveDocumentation(
                    ORDER_ID,
                    request(
                        answers(
                            "indication-condition",
                            DocumentationValue.of(
                                new DocumentationReference("Condition/someone-elses", "Asthma")))),
                    CLINICIAN))
        .isInstanceOf(DocumentationValidationException.class)
        .hasMessage(
            "'Condition/someone-elses' is not an answer the form offers for 'indication-condition'");
  }

  @Test
  void readOnlyItemsTakeNoAnswers() {
    assertThatThrownBy(
            () ->
                service.saveDocumentation(
                    ORDER_ID, request(answers("chart-indication-found", bool(false))), CLINICIAN))
        .isInstanceOf(DocumentationValidationException.class)
        .hasMessage("Question 'chart-indication-found' is read-only");
  }

  @Test
  void anExclusiveOptionCannotBeCombinedWithOthers() {
    assertThatThrownBy(
            () ->
                service.saveDocumentation(
                    ORDER_ID,
                    request(
                        answers(
                            "current-symptoms",
                            coding(DTR_ANSWERS, "chest-pain"),
                            coding(DTR_ANSWERS, "no-current-symptoms"))),
                    CLINICIAN))
        .isInstanceOf(DocumentationValidationException.class)
        .hasMessage("An exclusive answer to 'current-symptoms' cannot be combined with others");
  }

  @Test
  void answersOfItemsDisabledByTheirExpressionAreDropped() {
    service.saveDocumentation(
        ORDER_ID,
        request(
            answers("prior-echo-done", bool(true)),
            answers("last-ejection-fraction", decimal("55")),
            answers("reduced-ejection-fraction-plan", text("No change"))),
        CLINICIAN);

    QuestionnaireResponse saved = fhir.stored(QuestionnaireResponse.class, "1");
    assertThat(answered(saved))
        .contains("last-ejection-fraction", "chart-indication-found")
        .doesNotContain("reduced-ejection-fraction-plan");
  }

  @Test
  void aLookupQuestionnaireOffersThePatientsCompletedResponsesToIt() {
    questionnairePackage = DtrFixtures.polysomnographyPackage();
    fhir.givenSearchResult(
        QuestionnaireResponse.class,
        bundleOf(
            response("qr-echo", ECHO + "|1.0.0", QuestionnaireResponseStatus.COMPLETED),
            response("qr-echo-draft", ECHO + "|1.0.0", QuestionnaireResponseStatus.INPROGRESS),
            response(
                "qr-mri",
                "http://praxishealthplan.example/fhir/Questionnaire/mri-lumbar-spine|1.0.0",
                QuestionnaireResponseStatus.COMPLETED)));

    DocumentationResponse form = service.getDocumentation(ORDER_ID);

    DocumentationItem evaluation = item(form, "cardiac-evaluation");
    assertThat(evaluation.lookupQuestionnaire()).isEqualTo(ECHO + "|1.0.0");
    assertThat(evaluation.options())
        .extracting(option -> option.value().valueReference())
        .containsExactly(
            new DocumentationReference("QuestionnaireResponse/qr-echo", "Completed 2026-12-20"));
    assertThat(item(form, "body-weight").unitOptions())
        .extracting(unit -> unit.code())
        .containsExactly("kg", "[lb_av]");
    assertThat(item(form, "body-height").unitOptions())
        .extracting(unit -> unit.code())
        .containsExactly("cm", "[in_i]");
    assertThat(item(form, "bmi").calculated()).isTrue();
  }

  @Test
  void aSavedQuantityHasTheUnitOfItsOptionAndTheCalculatedBodyMassIndex() {
    questionnairePackage = DtrFixtures.polysomnographyPackage();

    service.saveDocumentation(
        ORDER_ID,
        request(
            answers("body-weight", quantity("220", "[lb_av]")),
            answers("body-height", quantity("70", "[in_i]"))),
        CLINICIAN);

    QuestionnaireResponse saved = fhir.stored(QuestionnaireResponse.class, "1");
    assertThat(answer(saved, "body-weight").getValueQuantity().getUnit()).isEqualTo("(pound)");
    assertThat(answer(saved, "bmi").getValueDecimalType().getValue()).isEqualByComparingTo("31.6");
    assertThatThrownBy(
            () ->
                service.saveDocumentation(
                    ORDER_ID, request(answers("body-weight", quantity("80", "g"))), CLINICIAN))
        .isInstanceOf(DocumentationValidationException.class)
        .hasMessage("'g' is not a unit of 'body-weight'");
  }

  @Test
  void theBodyMassIndexFromTheCqlLibraryIsCalculatedOnEvaluateAndOnComplete() {
    questionnairePackage = DtrFixtures.polysomnographyPackage();
    DocumentationItemAnswers weight = answers("body-weight", quantity("80", "kg"));
    DocumentationItemAnswers height = answers("body-height", quantity("180", "cm"));

    DocumentationResponse evaluated =
        service.evaluateDocumentation(ORDER_ID, request(weight, height), CLINICIAN);

    assertThat(item(evaluated, "bmi").answers().getFirst().value().valueDecimal())
        .isEqualByComparingTo("24.7");
    assertThat(fhir.created()).isEmpty();

    service.completeDocumentation(
        ORDER_ID,
        request(
            answers("witnessed-apnea", bool(true)),
            answers("epworth-score", DtrServiceTest.integer(14)),
            weight,
            height,
            answers("home-sleep-test-done", bool(false)),
            answers("in-lab-reason", text("Severe daytime sleepiness while driving"))),
        CLINICIAN);

    QuestionnaireResponse saved = fhir.stored(QuestionnaireResponse.class, "1");
    assertThat(saved.getStatus()).isEqualTo(QuestionnaireResponseStatus.COMPLETED);
    assertThat(answer(saved, "bmi").getValueDecimalType().getValue()).isEqualByComparingTo("24.7");
    assertThat(DocumentationMapper.origin(answer(saved, "bmi"))).isEqualTo("auto-client");
  }

  @Test
  void aValueSetMissingFromThePackageIsExpandedByThePayerTerminologyServer() {
    DtrPackage sleep = DtrFixtures.polysomnographyPackage();
    questionnairePackage =
        new DtrPackage(
            sleep.questionnaire(),
            sleep.response(),
            sleep.valueSets().stream()
                .filter(valueSet -> !valueSet.getUrl().endsWith("/body-height-units"))
                .toList(),
            sleep.libraries());
    ValueSet units =
        DtrFixtures.parse(ValueSet.class, "terminology/valuesets/valueset-body-height-units.json");
    when(dtrClient.isPayerFhirBase("http://praxishealthplan.example/fhir")).thenReturn(true);
    when(dtrClient.expandValueSet(
            "http://praxishealthplan.example/fhir/ValueSet/body-height-units|1.0.0"))
        .thenReturn(Optional.of(units));

    DocumentationResponse form = service.getDocumentation(ORDER_ID);

    assertThat(item(form, "body-height").unitOptions())
        .extracting(unit -> unit.code())
        .containsExactly("cm", "[in_i]");
  }

  @Test
  void anotherTerminologyServerIsNotContacted() {
    DtrPackage sleep = DtrFixtures.polysomnographyPackage();
    questionnairePackage =
        new DtrPackage(sleep.questionnaire(), sleep.response(), List.of(), sleep.libraries());

    DocumentationResponse form = service.getDocumentation(ORDER_ID);

    assertThat(item(form, "body-height").unitOptions()).isEmpty();
    verify(dtrClient, never()).expandValueSet(anyString());
  }

  private static DocumentationRequest requiredAnswers(boolean signed) {
    return new DocumentationRequest(
        List.of(
            answers("indication", text("Heart failure")),
            answers("symptoms-new-or-worse", bool(true)),
            answers("prior-echo-done", bool(false))),
        signed);
  }

  private static Condition condition(String code, String display) {
    Condition condition = new Condition();
    condition.setId("condition-" + code);
    condition.setSubject(new Reference("Patient/" + PATIENT_ID));
    condition.setCode(new CodeableConcept().addCoding(new Coding().setCode(code)).setText(display));
    return condition;
  }

  private static QuestionnaireResponse response(
      String id, String questionnaire, QuestionnaireResponseStatus status) {
    QuestionnaireResponse response = new QuestionnaireResponse();
    response.setId(id);
    response.setQuestionnaire(questionnaire);
    response.setStatus(status);
    response.setAuthoredElement(new DateTimeType("2026-12-20T15:05:00Z"));
    return response;
  }

  private static DocumentationRequest request(DocumentationItemAnswers... answers) {
    return new DocumentationRequest(List.of(answers));
  }

  private static DocumentationItemAnswers answers(String linkId, DocumentationValue... values) {
    return new DocumentationItemAnswers(linkId, List.of(values));
  }

  private static DocumentationValue quantity(String value, String code) {
    return DocumentationValue.of(
        new DocumentationQuantity(new BigDecimal(value), null, UCUM, code));
  }

  private static DocumentationValue text(String value) {
    return DtrServiceTest.text(value);
  }

  private static DocumentationValue bool(boolean value) {
    return DtrServiceTest.bool(value);
  }

  private static DocumentationValue decimal(String value) {
    return DtrServiceTest.decimal(value);
  }

  private static DocumentationValue date(String value) {
    return DtrServiceTest.date(value);
  }

  private static DocumentationValue coding(String system, String code) {
    return DtrServiceTest.coding(system, code);
  }

  private static DocumentationItem item(DocumentationResponse form, String linkId) {
    return flattenItems(form.items())
        .filter(item -> item.linkId().equals(linkId))
        .findFirst()
        .orElseThrow();
  }

  private static Stream<DocumentationItem> flattenItems(List<DocumentationItem> items) {
    return items.stream()
        .flatMap(item -> Stream.concat(Stream.of(item), flattenItems(item.items())));
  }

  private static Stream<QuestionnaireResponseItemComponent> flatten(
      List<QuestionnaireResponseItemComponent> items) {
    return items.stream().flatMap(item -> Stream.concat(Stream.of(item), flatten(item.getItem())));
  }

  private static List<String> answered(QuestionnaireResponse response) {
    return flatten(response.getItem())
        .filter(QuestionnaireResponseItemComponent::hasAnswer)
        .map(QuestionnaireResponseItemComponent::getLinkId)
        .toList();
  }

  private static QuestionnaireResponseItemAnswerComponent answer(
      QuestionnaireResponse response, String linkId) {
    return flatten(response.getItem())
        .filter(item -> item.getLinkId().equals(linkId))
        .findFirst()
        .orElseThrow()
        .getAnswerFirstRep();
  }
}
