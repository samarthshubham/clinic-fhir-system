package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.support.GoldenFhir.assertMatchesGolden;
import static io.github.samarthshubham.payer.support.GoldenFhir.fixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import io.github.samarthshubham.payer.support.FhirClientStub;
import io.github.samarthshubham.payer.support.HomeOxygenForm;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.CoverageEligibilityResponse;
import org.hl7.fhir.r4.model.DeviceRequest;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.Library;
import org.hl7.fhir.r4.model.MedicationRequest;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

class QuestionnairePackageServiceTest {

  private static final String BASE = "http://praxishealthplan.example/fhir/";
  private static final String FHIR_BASE = "http://praxishealthplan.example/fhir";
  private static final String PSG = BASE + "Questionnaire/polysomnography";
  private static final String MRI = BASE + "Questionnaire/mri-lumbar-spine";
  private static final String SNOMED = "http://snomed.info/sct";
  private static final String CPT = "http://www.ama-assn.org/go/cpt";

  private static final String MEMBER_ID = "PHP-10003";
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-11-01T10:15:30Z"), ZoneOffset.UTC);

  private final FhirClientStub payerHapi = new FhirClientStub();
  private final CanonicalResources canonicalResources = new CanonicalResources(payerHapi.client());
  private final CoverageAssertionService coverageAssertions =
      new CoverageAssertionService(payerHapi.client(), Runnable::run, CLOCK);
  private final QuestionnairePackageService service =
      new QuestionnairePackageService(
          canonicalResources,
          new ValueSetExpansionService(payerHapi.client(), canonicalResources, CLOCK),
          new CoverageRuleService(new ClassPathResource("coverage-rules.yaml")),
          new MemberCoverageService(payerHapi.client()),
          coverageAssertions,
          CLOCK);

  private Questionnaire polysomnography;
  private Questionnaire mri;

  @BeforeEach
  void storeThePolysomnographyAndMriPackages() {
    payerHapi.givenSearchResult(Coverage.class, FhirClientStub.bundleOf(payerCoverage()));
    polysomnography =
        fixture(
            Questionnaire.class, "terminology/questionnaires/questionnaire-polysomnography.json");
    mri =
        fixture(
            Questionnaire.class, "terminology/questionnaires/questionnaire-mri-lumbar-spine.json");
    payerHapi.givenSearchResult(Questionnaire.class, FhirClientStub.bundleOf(polysomnography, mri));
    payerHapi.givenSearchResult(
        Library.class,
        FhirClientStub.bundleOf(
            fixture(Library.class, "terminology/libraries/library-polysomnography.json"),
            fixture(Library.class, "terminology/libraries/library-mri-lumbar-spine.json")));
    payerHapi.givenSearchResult(
        ValueSet.class,
        FhirClientStub.bundleOf(
            fixture(
                ValueSet.class, "terminology/valuesets/valueset-sleep-study-comorbidities.json"),
            fixture(ValueSet.class, "terminology/valuesets/valueset-lumbar-spine-indications.json"),
            fixture(ValueSet.class, "terminology/valuesets/valueset-body-height-units.json")));
  }

  @Test
  void polysomnographyOrderWithCptAndSnomedGetsItsPackage() {
    ServiceRequest order = order("psg-1", coding(CPT, "95810"), coding(SNOMED, "60554003"));

    Parameters output = packages(List.of(order), List.of(), null);

    Bundle bundle = onlyPackage(output);
    assertThat(bundle.getEntry())
        .extracting(entry -> entry.getResource().fhirType() + "/" + entry.getResource().getIdPart())
        .containsExactly(
            "Questionnaire/polysomnography",
            "QuestionnaireResponse/" + bundle.getEntry().get(1).getResource().getIdPart(),
            "Library/polysomnography-prepopulation",
            "ValueSet/body-height-units",
            "ValueSet/sleep-study-comorbidities");
    assertThat(payerHapi.lastSearchCriteria(Questionnaire.class))
        .containsExactly("url=" + PSG, "_count=100");
    assertThat(payerHapi.lastSearchCriteria(Library.class))
        .containsExactly("url=" + BASE + "Library/polysomnography-prepopulation", "_count=100");
    assertThat(payerHapi.lastSearchCriteria(ValueSet.class))
        .containsExactly(
            "url="
                + BASE
                + "ValueSet/body-height-units,"
                + BASE
                + "ValueSet/sleep-study-comorbidities",
            "_count=100");
    assertThat(output.getParameter("outcome")).isNull();
  }

  @Test
  void emptyResponseIsForTheMemberCoverageAndOrder() {
    Parameters output =
        packages(List.of(order("psg-1", coding(SNOMED, "60554003"))), List.of(), null);

    QuestionnaireResponse response =
        (QuestionnaireResponse) onlyPackage(output).getEntry().get(1).getResource();
    assertThat(response.getStatus())
        .isEqualTo(QuestionnaireResponse.QuestionnaireResponseStatus.INPROGRESS);
    assertThat(response.getQuestionnaire()).isEqualTo(PSG + "|1.0.0");
    assertThat(response.getSubject().getReference()).isEqualTo("Patient/gerald-horton");
    assertThat(
            ((Reference)
                    response.getExtensionByUrl(QuestionnairePackageService.QR_COVERAGE).getValue())
                .getReference())
        .isEqualTo("Coverage/coverage-1");
    assertThat(
            ((Reference)
                    response.getExtensionByUrl(QuestionnairePackageService.QR_CONTEXT).getValue())
                .getReference())
        .isEqualTo("ServiceRequest/psg-1");
    assertThat(response.getAuthoredElement().getValueAsString())
        .isEqualTo("2026-11-01T10:15:30+00:00");
    assertThat(response.getItem()).isEmpty();
  }

  @Test
  void samePackageRequestGetsTheSameResponseId() {
    ServiceRequest order = order("psg-1", coding(SNOMED, "60554003"));

    String first = responseId(packages(List.of(order), List.of(), null));
    String second = responseId(packages(List.of(order), List.of(), null));

    assertThat(first).isEqualTo(second);
    assertThat(
            onlyPackage(packages(List.of(order), List.of(), null)).getEntry().get(1).getFullUrl())
        .isEqualTo("urn:uuid:" + first);
  }

  @Test
  void ordersAndRequestedCanonicalsForTheSameQuestionnaireShareOnePackage() {
    Parameters output =
        packages(
            List.of(
                order("psg-1", coding(SNOMED, "60554003")),
                order("psg-2", coding(SNOMED, "60554003"))),
            List.of(PSG),
            null);

    QuestionnaireResponse response =
        (QuestionnaireResponse) onlyPackage(output).getEntry().get(1).getResource();
    assertThat(response.getExtensionsByUrl(QuestionnairePackageService.QR_CONTEXT)).hasSize(2);
  }

  @Test
  void twoOrdersGetTwoPackages() {
    Parameters output =
        packages(
            List.of(
                order("psg-1", coding(SNOMED, "60554003")), order("mri-1", coding(CPT, "72148"))),
            List.of(),
            null);

    assertThat(output.getParameter())
        .extracting(Parameters.ParametersParameterComponent::getName)
        .containsExactly("packagebundle", "packagebundle");
    assertThat(payerHapi.lastSearchCriteria(Questionnaire.class))
        .containsExactly("url=" + PSG + "," + MRI, "_count=100");
  }

  @Test
  void deviceAndMedicationRequestsAreReadForTheirCodes() {
    DeviceRequest device = new DeviceRequest();
    device.setId("dr-1");
    device.setCode(new CodeableConcept(coding(SNOMED, "60554003")));
    MedicationRequest medication = new MedicationRequest();
    medication.setMedication(new Reference("Medication/m1"));

    Parameters output = packages(List.of(device, medication), List.of(), null);

    assertThat(output.getParameter("packagebundle")).isNotNull();
    assertThat(output.getParameter()).hasSize(1);
  }

  @Test
  void ordersThatNeedNoDocumentationGetOnlyAnInformationOutcome() {
    Parameters output =
        packages(List.of(order("cbc-1", coding("http://loinc.org", "58410-2"))), List.of(), null);

    assertThat(output.getParameter())
        .extracting(Parameters.ParametersParameterComponent::getName)
        .containsExactly("outcome");
    assertThat(issue(output).getSeverity()).isEqualTo(OperationOutcome.IssueSeverity.INFORMATION);
    assertThat(payerHapi.searchCount(Questionnaire.class)).isZero();
  }

  @Test
  void unknownQuestionnaireGetsANotFoundWarning() {
    Parameters output = packages(List.of(), List.of(BASE + "Questionnaire/unknown"), null);

    assertThat(output.getParameter("packagebundle")).isNull();
    assertThat(issue(output).getCode()).isEqualTo(OperationOutcome.IssueType.NOTFOUND);
    assertThat(issue(output).getDiagnostics()).contains("Questionnaire/unknown");
  }

  @Test
  void versionedCanonicalMatchesOnlyThatVersion() {
    polysomnography.setVersion("2.0.0");

    assertThat(packages(List.of(), List.of(PSG + "|2.0.0"), null).getParameter("packagebundle"))
        .isNotNull();
    assertThat(packages(List.of(), List.of(PSG + "|1.0.0"), null).getParameter("packagebundle"))
        .isNull();
    assertThat(payerHapi.lastSearchCriteria(Questionnaire.class))
        .containsExactly("url=" + PSG, "_count=100");
  }

  @Test
  void versionedLibraryCanonicalIsSearchedWithoutItsVersion() {
    Library library = fixture(Library.class, "terminology/libraries/library-polysomnography.json");
    library.setVersion("2.0.0");
    payerHapi.givenSearchResult(Library.class, FhirClientStub.bundleOf(library));
    Extension cqfLibrary =
        polysomnography.getExtensionByUrl("http://hl7.org/fhir/StructureDefinition/cqf-library");
    String libraryUrl = library.getUrl();
    cqfLibrary.setValue(new CanonicalType(libraryUrl + "|2.0.0"));

    assertThat(onlyPackage(packages(List.of(), List.of(PSG), null)).getEntry())
        .extracting(entry -> entry.getResource().fhirType())
        .contains("Library");
    assertThat(payerHapi.lastSearchCriteria(Library.class)).contains("url=" + libraryUrl);
  }

  @Test
  void versionedQuestionnaireIsNamedWithItsVersionInTheResponse() {
    polysomnography.setVersion("2.0.0");

    QuestionnaireResponse response =
        (QuestionnaireResponse)
            onlyPackage(packages(List.of(), List.of(PSG), null)).getEntry().get(1).getResource();

    assertThat(response.getQuestionnaire()).isEqualTo(PSG + "|2.0.0");
  }

  @Test
  void missingLibraryOrValueSetIsWarnedAndLeftOut() {
    payerHapi.givenSearchResult(Library.class, new Bundle());

    Parameters output = packages(List.of(), List.of(PSG), null);

    assertThat(onlyPackage(output).getEntry())
        .extracting(entry -> entry.getResource().fhirType())
        .containsExactly("Questionnaire", "QuestionnaireResponse", "ValueSet", "ValueSet");
    assertThat(issue(output).getDiagnostics()).contains("Library/polysomnography-prepopulation");
  }

  @Test
  void storedVersionDetailsAreNotSentInThePackage() {
    polysomnography.setId("http://localhost:8081/fhir/Questionnaire/polysomnography/_history/3");
    polysomnography.getMeta().setVersionId("3").setLastUpdated(new Date()).setSource("#abc");

    Questionnaire sent =
        (Questionnaire)
            onlyPackage(packages(List.of(), List.of(PSG), null)).getEntryFirstRep().getResource();

    assertThat(sent.getId()).isEqualTo("polysomnography");
    assertThat(sent.getMeta().hasVersionId()).isFalse();
    assertThat(sent.getMeta().hasLastUpdated()).isFalse();
    assertThat(sent.getMeta().hasSource()).isFalse();
    assertThat(sent.getMeta().getProfile()).isNotEmpty();
  }

  @Test
  void changedSinceLeavesOutPackagesThatHaveNotChanged() {
    Date lastWeek = new Date(System.currentTimeMillis() - 7L * 24 * 3600 * 1000);
    Date yesterday = new Date(System.currentTimeMillis() - 24L * 3600 * 1000);
    Date now = new Date();
    stampLastUpdated(lastWeek);

    assertThat(packages(List.of(), List.of(PSG), yesterday).getParameter("packagebundle")).isNull();

    polysomnography.getMeta().setLastUpdated(now);
    assertThat(packages(List.of(), List.of(PSG), yesterday).getParameter("packagebundle"))
        .isNotNull();
  }

  private void stampLastUpdated(Date date) {
    polysomnography.getMeta().setLastUpdated(date);
    Library library = fixture(Library.class, "terminology/libraries/library-polysomnography.json");
    library.getMeta().setLastUpdated(date);
    ValueSet valueSet =
        fixture(ValueSet.class, "terminology/valuesets/valueset-sleep-study-comorbidities.json");
    valueSet.getMeta().setLastUpdated(date);
    payerHapi.givenSearchResult(Library.class, FhirClientStub.bundleOf(library));
    payerHapi.givenSearchResult(ValueSet.class, FhirClientStub.bundleOf(valueSet));
  }

  @Test
  void unknownMemberIsASourceDataError() {
    payerHapi.givenSearchResult(Coverage.class, new Bundle());

    assertThatThrownBy(() -> packages(List.of(), List.of(PSG), null))
        .isInstanceOfSatisfying(
            UnprocessableEntityException.class,
            e ->
                assertThat(((OperationOutcome) e.getOperationOutcome()).getIssueFirstRep())
                    .satisfies(
                        issue -> {
                          assertThat(issue.getSeverity())
                              .isEqualTo(OperationOutcome.IssueSeverity.ERROR);
                          assertThat(issue.getCode())
                              .isEqualTo(OperationOutcome.IssueType.NOTFOUND);
                          assertThat(issue.getDiagnostics()).contains("no member");
                        }));
    assertThat(payerHapi.lastSearchCriteria(Coverage.class))
        .contains(
            "identifier=http://praxishealthplan.example/fhir/identifier/member-id|" + MEMBER_ID);
  }

  @Test
  void contextIdGetsThePackageItsCoverageAssertionAskedFor() {
    payerHapi.givenSearchResult(
        CoverageEligibilityResponse.class,
        FhirClientStub.bundleOf(
            coverageAssertions.toResponse(assertion("assertion-1", MEMBER_ID, MRI))));

    Parameters output =
        service.questionnairePackages(
            coverage(), List.of(), List.of(), "assertion-1", null, FHIR_BASE);

    assertThat(onlyPackage(output).getEntryFirstRep().getResource().getIdPart())
        .isEqualTo("mri-lumbar-spine");
    assertThat(payerHapi.lastSearchCriteria(CoverageEligibilityResponse.class))
        .contains("identifier=" + CoverageAssertionService.ASSERTION_SYSTEM + "|assertion-1");
  }

  @Test
  void unknownContextIdIsASourceDataError() {
    payerHapi.givenSearchResult(CoverageEligibilityResponse.class, new Bundle());

    assertThatThrownBy(
            () ->
                service.questionnairePackages(
                    coverage(), List.of(), List.of(PSG), "unknown-assertion", null, FHIR_BASE))
        .isInstanceOf(UnprocessableEntityException.class)
        .hasMessageContaining("no coverage assertion unknown-assertion");
  }

  @Test
  void anotherMembersContextIdIsASourceDataError() {
    payerHapi.givenSearchResult(
        CoverageEligibilityResponse.class,
        FhirClientStub.bundleOf(
            coverageAssertions.toResponse(assertion("assertion-1", "PHP-10001", MRI))));

    assertThatThrownBy(
            () ->
                service.questionnairePackages(
                    coverage(), List.of(), List.of(), "assertion-1", null, FHIR_BASE))
        .isInstanceOf(UnprocessableEntityException.class);
  }

  @Test
  void valueSetIsExpandedFromItsCodesAsOfNow() {
    ValueSet valueSet =
        fixture(ValueSet.class, "terminology/valuesets/valueset-sleep-study-comorbidities.json");

    ValueSet sent =
        (ValueSet)
            onlyPackage(packages(List.of(), List.of(PSG), null)).getEntry().stream()
                .map(Bundle.BundleEntryComponent::getResource)
                .filter(ValueSet.class::isInstance)
                .map(ValueSet.class::cast)
                .filter(candidate -> candidate.getUrl().equals(valueSet.getUrl()))
                .findFirst()
                .orElseThrow();

    assertThat(sent.getExpansion().getTimestampElement().getValueAsString())
        .isEqualTo("2026-11-01T10:15:30+00:00");
    assertThat(sent.getExpansion().getContains())
        .extracting(ValueSet.ValueSetExpansionContainsComponent::getCode)
        .containsExactlyElementsOf(
            valueSet.getCompose().getInclude().stream()
                .flatMap(include -> include.getConcept().stream())
                .map(ValueSet.ConceptReferenceComponent::getCode)
                .toList());
    assertThat(sent.getExpansion().getTotal()).isEqualTo(sent.getExpansion().getContains().size());
  }

  @Test
  void valueSetWithAFilterKeepsItsStoredExpansion() {
    ValueSet valueSet =
        fixture(ValueSet.class, "terminology/valuesets/valueset-sleep-study-comorbidities.json");
    valueSet.getCompose().getIncludeFirstRep().addFilter().setProperty("concept").setValue("x");
    valueSet.getExpansion().setTimestamp(new Date(0));
    payerHapi.givenSearchResult(ValueSet.class, FhirClientStub.bundleOf(valueSet));

    ValueSet sent =
        (ValueSet)
            onlyPackage(packages(List.of(), List.of(PSG), null)).getEntry().getLast().getResource();

    assertThat(sent.getExpansion().getTimestamp()).isEqualTo(new Date(0));
  }

  @Test
  void adaptiveFormIsPackagedWithAnEmptyContainedForm() {
    HomeOxygenForm.store(payerHapi);

    Parameters output =
        service.questionnairePackages(
            coverage(), List.of(), List.of(HomeOxygenForm.URL), null, null, FHIR_BASE);

    assertMatchesGolden(output, "dtr/questionnaire-package-output-home-oxygen.json");
  }

  @Test
  void preferredTerminologyServerIsThisServersFhirBase() {
    payerHapi.givenSearchResult(Questionnaire.class, FhirClientStub.bundleOf(polysomnography, mri));

    Bundle bundle =
        onlyPackage(
            service.questionnairePackages(
                coverage(),
                List.of(),
                List.of(PSG),
                null,
                null,
                "https://payer.example.test/fhir"));

    Questionnaire published = (Questionnaire) bundle.getEntryFirstRep().getResource();
    assertThat(
            published
                .getExtensionByUrl(QuestionnairePackageService.TERMINOLOGY_SERVER)
                .getValue()
                .primitiveValue())
        .isEqualTo("https://payer.example.test/fhir");
    assertThat(
            polysomnography
                .getExtensionByUrl(QuestionnairePackageService.TERMINOLOGY_SERVER)
                .getValue()
                .primitiveValue())
        .isEqualTo(QuestionnairePackageService.PAYER_BASE);
  }

  @Test
  void adaptiveFormWithoutItsQuestionsIsWarnedAndLeftOut() {
    payerHapi.givenSearchResult(
        Questionnaire.class,
        FhirClientStub.bundleOf(
            fixture(
                Questionnaire.class, "terminology/questionnaires/questionnaire-home-oxygen.json")));

    Parameters output =
        service.questionnairePackages(
            coverage(), List.of(), List.of(HomeOxygenForm.URL), null, null, FHIR_BASE);

    assertThat(output.getParameter())
        .extracting(Parameters.ParametersParameterComponent::getName)
        .containsExactly("outcome");
  }

  private static CoverageAssertionService.DocumentationAssertion assertion(
      String id, String memberId, String questionnaire) {
    return new CoverageAssertionService.DocumentationAssertion(
        id,
        "hook-1",
        memberId,
        "coverage-gerald-horton",
        "Praxis Health Plan",
        new CodeableConcept(new Coding(CPT, "72148", null)),
        questionnaire);
  }

  private static Coverage payerCoverage() {
    Coverage coverage = new Coverage();
    coverage.setId("coverage-gerald-horton");
    coverage.setStatus(Coverage.CoverageStatus.ACTIVE);
    coverage
        .addIdentifier()
        .setSystem("http://praxishealthplan.example/fhir/identifier/member-id")
        .setValue(MEMBER_ID);
    return coverage;
  }

  private Parameters packages(List<Resource> orders, List<String> canonicals, Date changedSince) {
    payerHapi.givenSearchResult(Questionnaire.class, FhirClientStub.bundleOf(polysomnography, mri));
    return service.questionnairePackages(
        coverage(), orders, canonicals, null, changedSince, FHIR_BASE);
  }

  private static Bundle onlyPackage(Parameters output) {
    List<Parameters.ParametersParameterComponent> packages =
        output.getParameter().stream().filter(p -> p.getName().equals("packagebundle")).toList();
    assertThat(packages).hasSize(1);
    return (Bundle) packages.get(0).getResource();
  }

  private static String responseId(Parameters output) {
    return onlyPackage(output).getEntry().get(1).getResource().getIdPart();
  }

  private static OperationOutcome.OperationOutcomeIssueComponent issue(Parameters output) {
    return ((OperationOutcome) output.getParameter("outcome").getResource()).getIssueFirstRep();
  }

  private static Coverage coverage() {
    Coverage coverage = new Coverage();
    coverage.setId("coverage-1");
    coverage
        .addIdentifier()
        .setSystem("http://praxishealthplan.example/fhir/identifier/member-id")
        .setValue(MEMBER_ID);
    coverage.setBeneficiary(new Reference("Patient/gerald-horton"));
    return coverage;
  }

  private static ServiceRequest order(String id, Coding... codings) {
    ServiceRequest order = new ServiceRequest();
    order.setId(id);
    CodeableConcept code = new CodeableConcept();
    for (Coding coding : codings) {
      code.addCoding(coding);
    }
    order.setCode(code);
    return order;
  }

  private static Coding coding(String system, String code) {
    return new Coding(system, code, null);
  }
}
