package io.github.samarthshubham.payer.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.client.exceptions.FhirClientConnectionException;
import io.github.samarthshubham.payer.support.FhirClientStub;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.CoverageEligibilityResponse;
import org.junit.jupiter.api.Test;

class CoverageAssertionServiceTest {

  private static final Instant NOW = Instant.parse("2026-11-11T09:30:00Z");
  private static final String MRI =
      "http://praxishealthplan.example/fhir/Questionnaire/mri-lumbar-spine";

  private final FhirClientStub payerHapi = new FhirClientStub();
  private final CoverageAssertionService service =
      new CoverageAssertionService(
          payerHapi.client(), Runnable::run, Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void assertionIsStoredForItsMemberCoverageServiceAndQuestionnaire() {
    service.record(assertion("PHP-10005"));

    CoverageEligibilityResponse stored =
        payerHapi.created(CoverageEligibilityResponse.class).getFirst();
    assertThat(stored.getIdentifierFirstRep().getSystem())
        .isEqualTo(CoverageAssertionService.ASSERTION_SYSTEM);
    assertThat(stored.getIdentifierFirstRep().getValue()).isEqualTo("assertion-1");
    assertThat(stored.getPurpose())
        .extracting(purpose -> purpose.getValue())
        .containsExactly(CoverageEligibilityResponse.EligibilityResponsePurpose.AUTHREQUIREMENTS);
    assertThat(stored.getPatient().getIdentifier().getValue()).isEqualTo("PHP-10005");
    assertThat(stored.getRequest().getIdentifier().getValue()).isEqualTo("hook-1");
    assertThat(stored.getCreated().toInstant()).isEqualTo(NOW);
    assertThat(stored.getInsurer().getDisplay()).isEqualTo("Praxis Health Plan");
    CoverageEligibilityResponse.InsuranceComponent insurance = stored.getInsuranceFirstRep();
    assertThat(insurance.getCoverage().getReference()).isEqualTo("Coverage/payer-coverage");
    assertThat(insurance.getItemFirstRep().getProductOrService().getCodingFirstRep().getCode())
        .isEqualTo("72148");
    assertThat(insurance.getItemFirstRep().getAuthorizationRequired()).isTrue();
    assertThat(insurance.getItemFirstRep().getAuthorizationUrl()).isEqualTo(MRI);
  }

  @Test
  void storedAssertionGivesItsQuestionnaireOnlyToItsMember() {
    payerHapi.givenSearchResult(
        CoverageEligibilityResponse.class,
        FhirClientStub.bundleOf(service.toResponse(assertion("PHP-10005"))));

    assertThat(service.questionnaires("assertion-1", "PHP-10005")).containsExactly(MRI);
    assertThat(service.questionnaires("assertion-1", "PHP-10001")).isEmpty();
  }

  @Test
  void blankContextIdIsNotLookedUp() {
    assertThat(service.questionnaires(" ", "PHP-10005")).isEmpty();
    assertThat(payerHapi.searchCount(CoverageEligibilityResponse.class)).isZero();
  }

  @Test
  void unknownContextIdHasNoQuestionnaires() {
    payerHapi.givenSearchResult(CoverageEligibilityResponse.class, new Bundle());

    assertThat(service.questionnaires("assertion-1", "PHP-10005")).isEmpty();
  }

  @Test
  void payerHapiFailureDoesNotFailTheCaller() {
    IGenericClient failing = mock(IGenericClient.class);
    when(failing.create()).thenThrow(new FhirClientConnectionException("down"));
    CoverageAssertionService failingService =
        new CoverageAssertionService(failing, Runnable::run, Clock.fixed(NOW, ZoneOffset.UTC));

    assertThatCode(() -> failingService.record(assertion("PHP-10005"))).doesNotThrowAnyException();
  }

  private static CoverageAssertionService.DocumentationAssertion assertion(String memberId) {
    return new CoverageAssertionService.DocumentationAssertion(
        "assertion-1",
        "hook-1",
        memberId,
        "payer-coverage",
        "Praxis Health Plan",
        new CodeableConcept(new Coding("http://www.ama-assn.org/go/cpt", "72148", null)),
        MRI);
  }
}
