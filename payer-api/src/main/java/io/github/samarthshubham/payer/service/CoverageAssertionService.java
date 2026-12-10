package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import io.github.samarthshubham.payer.mapper.MemberMapper;
import io.github.samarthshubham.payer.mapper.PageMapper;
import java.time.Clock;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.CoverageEligibilityResponse;
import org.hl7.fhir.r4.model.Enumerations;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.UriType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

/**
 * Keeps each CRD coverage assertion that asks for documentation as a CoverageEligibilityResponse,
 * so a DTR {@code $questionnaire-package} request can name it as its context id.
 */
@Service
public class CoverageAssertionService {

  public static final String ASSERTION_SYSTEM =
      "http://praxishealthplan.example/fhir/identifier/coverage-assertion";

  private static final Logger log = LoggerFactory.getLogger(CoverageAssertionService.class);

  private final IGenericClient fhirClient;
  private final TaskExecutor executor;
  private final Clock clock;

  public CoverageAssertionService(
      IGenericClient fhirClient,
      @Qualifier("applicationTaskExecutor") TaskExecutor executor,
      Clock clock) {
    this.fhirClient = fhirClient;
    this.executor = executor;
    this.clock = clock;
  }

  public record DocumentationAssertion(
      String assertionId,
      String hookInstance,
      String memberId,
      String payerCoverageId,
      String payerName,
      CodeableConcept service,
      String questionnaire) {}

  /**
   * Writes the assertion in the background, so a slow payer HAPI never delays the CRD hook. A
   * retried hook keeps the assertion it already has.
   */
  public void record(DocumentationAssertion assertion) {
    CoverageEligibilityResponse response = toResponse(assertion);
    executor.execute(
        () -> {
          try {
            fhirClient
                .create()
                .resource(response)
                .conditionalByUrl(
                    "CoverageEligibilityResponse?identifier="
                        + ASSERTION_SYSTEM
                        + "|"
                        + assertion.assertionId())
                .execute();
          } catch (RuntimeException e) {
            log.warn(
                "Could not store coverage assertion {}: {}",
                assertion.assertionId(),
                e.getMessage());
          }
        });
  }

  /** The Questionnaires a stored assertion asks for, when it belongs to this member. */
  public List<String> questionnaires(String assertionId, String memberId) {
    if (assertionId == null || assertionId.isBlank() || memberId == null) {
      return List.of();
    }
    Bundle bundle =
        fhirClient
            .search()
            .forResource(CoverageEligibilityResponse.class)
            .where(
                CoverageEligibilityResponse.IDENTIFIER
                    .exactly()
                    .systemAndCode(ASSERTION_SYSTEM, assertionId.trim()))
            .count(MemberService.MAX_RESULTS)
            .returnBundle(Bundle.class)
            .execute();
    return PageMapper.resources(bundle, CoverageEligibilityResponse.class).stream()
        .filter(response -> memberId.equals(response.getPatient().getIdentifier().getValue()))
        .flatMap(response -> response.getInsurance().stream())
        .flatMap(insurance -> insurance.getItem().stream())
        .map(CoverageEligibilityResponse.ItemsComponent::getAuthorizationUrl)
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }

  CoverageEligibilityResponse toResponse(DocumentationAssertion assertion) {
    CoverageEligibilityResponse response = new CoverageEligibilityResponse();
    response.addIdentifier().setSystem(ASSERTION_SYSTEM).setValue(assertion.assertionId());
    response.setStatus(CoverageEligibilityResponse.EligibilityResponseStatus.ACTIVE);
    response.addPurpose(CoverageEligibilityResponse.EligibilityResponsePurpose.AUTHREQUIREMENTS);
    response.setPatient(
        new Reference()
            .setIdentifier(
                new Identifier()
                    .setSystem(MemberMapper.MEMBER_ID_SYSTEM)
                    .setValue(assertion.memberId())));
    response.setCreated(Date.from(clock.instant()));
    response.setRequest(
        new Reference().setIdentifier(new Identifier().setValue(assertion.hookInstance())));
    response.setOutcome(Enumerations.RemittanceOutcome.COMPLETE);
    response.setInsurer(new Reference().setDisplay(assertion.payerName()));
    CoverageEligibilityResponse.InsuranceComponent insurance =
        response
            .addInsurance()
            .setCoverage(new Reference("Coverage/" + assertion.payerCoverageId()));
    insurance
        .addItem()
        .setProductOrService(assertion.service())
        .setAuthorizationRequired(true)
        .addAuthorizationSupporting(new CodeableConcept().setText("Clinical documentation"))
        .setAuthorizationUrlElement(new UriType(assertion.questionnaire()));
    return response;
  }
}
