package io.github.samarthshubham.payer.interop;

import static io.github.samarthshubham.payer.support.GoldenFhir.assertMatchesGolden;
import static io.github.samarthshubham.payer.support.GoldenFhir.fixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.client.api.ServerValidationModeEnum;
import ca.uhn.fhir.rest.client.interceptor.BearerTokenAuthInterceptor;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import io.github.samarthshubham.payer.service.CoverageAssertionService;
import io.github.samarthshubham.payer.service.QuestionnairePackageService;
import io.github.samarthshubham.payer.service.TokenService;
import io.github.samarthshubham.payer.support.FhirClientStub;
import io.github.samarthshubham.payer.support.TestAuth;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.CoverageEligibilityResponse;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Library;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.UrlType;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.convention.TestBean;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class QuestionnairePackageInteropTest {

  private static final String CGM =
      "http://praxishealthplan.example/fhir/Questionnaire/continuous-glucose-monitor";
  private static final String MEMBER_ID_SYSTEM =
      "http://praxishealthplan.example/fhir/identifier/member-id";
  private static final FhirClientStub PAYER_HAPI = new FhirClientStub();

  @TestBean private IGenericClient fhirClient;

  @TestBean private Clock clock;

  @LocalServerPort private int port;

  @Autowired private TokenService tokenService;

  private IGenericClient clinicApi;

  static IGenericClient fhirClient() {
    return PAYER_HAPI.client();
  }

  static Clock clock() {
    return Clock.fixed(Instant.parse("2026-09-14T15:30:00Z"), ZoneOffset.UTC);
  }

  @BeforeEach
  void storeTheCgmPackageInThePayerHapi() {
    Coverage payerCoverage = coverage();
    payerCoverage.setId("payer-coverage-ramon-castillo");
    PAYER_HAPI.givenSearchResult(Coverage.class, FhirClientStub.bundleOf(payerCoverage));
    PAYER_HAPI.givenSearchResult(
        Questionnaire.class,
        FhirClientStub.bundleOf(
            fixture(
                Questionnaire.class,
                "terminology/questionnaires/questionnaire-continuous-glucose-monitor.json")));
    PAYER_HAPI.givenSearchResult(
        Library.class,
        FhirClientStub.bundleOf(
            fixture(
                Library.class, "terminology/libraries/library-continuous-glucose-monitor.json")));
    PAYER_HAPI.givenSearchResult(
        ValueSet.class,
        FhirClientStub.bundleOf(
            fixture(ValueSet.class, "terminology/valuesets/valueset-diabetes-types.json")));

    clinicApi =
        withToken(
            tokenService
                .issueSystemToken(TestAuth.CLIENT_ID, TestAuth.CLIENT_SCOPES)
                .accessToken());
  }

  @Test
  void goldenInputGetsTheGoldenPackage() {
    Parameters output =
        questionnairePackage(fixture(Parameters.class, "dtr/questionnaire-package-input.json"));

    Questionnaire published =
        (Questionnaire)
            ((Bundle) output.getParameter("packagebundle").getResource())
                .getEntryFirstRep()
                .getResource();
    Extension terminologyServer =
        published.getExtensionByUrl(
            "http://hl7.org/fhir/StructureDefinition/preferredTerminologyServer");
    assertThat(terminologyServer.getValue().primitiveValue())
        .isEqualTo("http://localhost:" + port + "/fhir");
    terminologyServer.setValue(new UrlType(QuestionnairePackageService.PAYER_BASE));
    assertMatchesGolden(output, "dtr/questionnaire-package-output-cgm.json");
    assertThat(PAYER_HAPI.lastSearchCriteria(Questionnaire.class)).contains("url=" + CGM);
  }

  @Test
  void questionnaireCanonicalWithoutAnOrderGetsItsPackage() {
    Parameters input = new Parameters();
    input.addParameter().setName("coverage").setResource(coverage());
    input.addParameter().setName("questionnaire").setValue(new CanonicalType(CGM));

    Parameters output = questionnairePackage(input);

    assertThat(output.getParameter())
        .extracting(Parameters.ParametersParameterComponent::getName)
        .containsExactly("packagebundle");
  }

  @Test
  void requestWithoutCoverageIsABadRequest() {
    Parameters input = new Parameters();
    input.addParameter().setName("questionnaire").setValue(new CanonicalType(CGM));

    assertThatThrownBy(() -> questionnairePackage(input))
        .isInstanceOfSatisfying(
            InvalidRequestException.class,
            e ->
                assertThat(((OperationOutcome) e.getOperationOutcome()).getIssueFirstRep())
                    .extracting(OperationOutcome.OperationOutcomeIssueComponent::getDiagnostics)
                    .asString()
                    .contains("coverage"));
  }

  @Test
  void requestWithOnlyACoverageIsABadRequest() {
    Parameters input = new Parameters();
    input.addParameter().setName("coverage").setResource(coverage());

    assertThatThrownBy(() -> questionnairePackage(input))
        .isInstanceOf(InvalidRequestException.class)
        .hasMessageContaining("at least one order, questionnaire or context");
  }

  @Test
  void contextOnlyRequestGetsThePackageOfItsCoverageAssertion() {
    CoverageEligibilityResponse assertion = new CoverageEligibilityResponse();
    assertion
        .addIdentifier()
        .setSystem(CoverageAssertionService.ASSERTION_SYSTEM)
        .setValue("assertion-cgm-1");
    assertion
        .getPatient()
        .setIdentifier(new Identifier().setSystem(MEMBER_ID_SYSTEM).setValue("PHP-10002"));
    assertion.addInsurance().addItem().setAuthorizationUrl(CGM);
    PAYER_HAPI.givenSearchResult(
        CoverageEligibilityResponse.class, FhirClientStub.bundleOf(assertion));
    Parameters input = new Parameters();
    input.addParameter().setName("coverage").setResource(coverage());
    input.addParameter().setName("context").setValue(new StringType("assertion-cgm-1"));

    Parameters output = questionnairePackage(input);

    assertThat(output.getParameter())
        .extracting(Parameters.ParametersParameterComponent::getName)
        .containsExactly("packagebundle");
    assertThat(PAYER_HAPI.lastSearchCriteria(Questionnaire.class)).contains("url=" + CGM);
  }

  @Test
  void unknownMemberIsUnprocessableWithAnOperationOutcome() {
    Parameters input = fixture(Parameters.class, "dtr/questionnaire-package-input.json");
    Coverage coverage = (Coverage) input.getParameter("coverage").getResource();
    coverage.getIdentifierFirstRep().setValue("PHP-00000");
    coverage.setSubscriberId("PHP-00000");
    PAYER_HAPI.givenSearchResult(Coverage.class, new Bundle());

    assertThatThrownBy(() -> questionnairePackage(input))
        .isInstanceOfSatisfying(
            UnprocessableEntityException.class,
            e ->
                assertThat(((OperationOutcome) e.getOperationOutcome()).getIssueFirstRep())
                    .extracting(OperationOutcome.OperationOutcomeIssueComponent::getCode)
                    .isEqualTo(OperationOutcome.IssueType.NOTFOUND));
  }

  @Test
  void questionnaireErrorReportIsAcknowledged() {
    OperationOutcome result = logQuestionnaireErrors(clinicApi, questionnaireErrorReport(true));

    assertThat(result.getIssueFirstRep().getSeverity())
        .isEqualTo(OperationOutcome.IssueSeverity.INFORMATION);
    assertThat(result.getIssueFirstRep().getDiagnostics()).contains("1 issue(s)").contains(CGM);
  }

  @Test
  void questionnaireErrorReportWithoutAnOperationOutcomeIsABadRequest() {
    assertThatThrownBy(() -> logQuestionnaireErrors(clinicApi, questionnaireErrorReport(false)))
        .isInstanceOf(InvalidRequestException.class);
  }

  @Test
  void memberTokenCannotReportQuestionnaireErrors() {
    IGenericClient member =
        withToken(tokenService.issueMemberToken(TestAuth.CLIENT_ID, "someone-else").accessToken());

    assertThatThrownBy(() -> logQuestionnaireErrors(member, questionnaireErrorReport(true)))
        .isInstanceOf(ForbiddenOperationException.class);
  }

  private static Parameters questionnaireErrorReport(boolean withOutcome) {
    Parameters report = new Parameters();
    report.addParameter().setName("questionnaire").setValue(new CanonicalType(CGM));
    if (withOutcome) {
      OperationOutcome outcome = new OperationOutcome();
      outcome
          .addIssue()
          .setSeverity(OperationOutcome.IssueSeverity.ERROR)
          .setCode(OperationOutcome.IssueType.PROCESSING)
          .setDiagnostics("Unable to evaluate a Questionnaire expression.");
      report.addParameter().setName("operationOutcome").setResource(outcome);
    }
    return report;
  }

  private static OperationOutcome logQuestionnaireErrors(IGenericClient client, Parameters report) {
    return client
        .operation()
        .onType(Questionnaire.class)
        .named(QuestionnairePackageProvider.LOG_ERRORS)
        .withParameters(report)
        .returnResourceType(OperationOutcome.class)
        .execute();
  }

  @Test
  void coverageWithoutABeneficiaryIsABadRequest() {
    Coverage coverage = coverage();
    coverage.setBeneficiary(null);
    Parameters input = new Parameters();
    input.addParameter().setName("coverage").setResource(coverage);
    input.addParameter().setName("questionnaire").setValue(new CanonicalType(CGM));

    assertThatThrownBy(() -> questionnairePackage(input))
        .isInstanceOf(InvalidRequestException.class)
        .hasMessageContaining("beneficiary");
  }

  @Test
  void memberTokenIsForbiddenEvenForAnotherMembersCoverage() {
    assertThatThrownBy(
            () ->
                questionnairePackage(
                    withToken(
                        tokenService
                            .issueMemberToken(TestAuth.CLIENT_ID, "someone-else")
                            .accessToken()),
                    fixture(Parameters.class, "dtr/questionnaire-package-input.json")))
        .isInstanceOf(ForbiddenOperationException.class);
  }

  private IGenericClient withToken(String token) {
    FhirContext fhirContext = FhirContext.forR4Cached();
    fhirContext.getRestfulClientFactory().setServerValidationMode(ServerValidationModeEnum.NEVER);
    IGenericClient client =
        fhirContext.newRestfulGenericClient("http://localhost:" + port + "/fhir");
    client.registerInterceptor(new BearerTokenAuthInterceptor(token));
    return client;
  }

  private Parameters questionnairePackage(Parameters input) {
    return questionnairePackage(clinicApi, input);
  }

  private static Parameters questionnairePackage(IGenericClient client, Parameters input) {
    return client
        .operation()
        .onType(Questionnaire.class)
        .named(QuestionnairePackageProvider.OPERATION)
        .withParameters(input)
        .execute();
  }

  private static Coverage coverage() {
    return (Coverage)
        fixture(Parameters.class, "dtr/questionnaire-package-input.json")
            .getParameter("coverage")
            .getResource();
  }
}
