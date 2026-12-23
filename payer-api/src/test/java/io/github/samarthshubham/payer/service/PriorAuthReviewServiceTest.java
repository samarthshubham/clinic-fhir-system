package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.service.ClaimSubmitService.DECISION_DEADLINE;
import static io.github.samarthshubham.payer.service.ClaimSubmitService.REVIEW_ACTION;
import static io.github.samarthshubham.payer.service.ClaimSubmitService.REVIEW_ACTION_CODE;
import static io.github.samarthshubham.payer.service.ClaimSubmitService.X12_REVIEW_ACTION_SYSTEM;
import static io.github.samarthshubham.payer.support.FhirClientStub.bundleOf;
import static io.github.samarthshubham.payer.support.MemberFixtures.GOLD_PLAN_NAME;
import static io.github.samarthshubham.payer.support.MemberFixtures.coverage;
import static io.github.samarthshubham.payer.support.MemberFixtures.member;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.server.exceptions.PreconditionFailedException;
import io.github.samarthshubham.payer.dto.PriorAuthDecisionRequest;
import io.github.samarthshubham.payer.dto.PriorAuthDecisionRequest.Decision;
import io.github.samarthshubham.payer.dto.PriorAuthReviewResponse;
import io.github.samarthshubham.payer.exception.PriorAuthConflictException;
import io.github.samarthshubham.payer.exception.ResourceNotFoundException;
import io.github.samarthshubham.payer.mapper.MemberMapper;
import io.github.samarthshubham.payer.mapper.PriorAuthReviewMapper;
import io.github.samarthshubham.payer.support.FhirClientStub;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import org.hl7.fhir.r4.model.Attachment;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Claim;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DocumentReference;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PriorAuthReviewServiceTest {

  private static final FhirContext FHIR = FhirContext.forR4Cached();
  private static final Instant NOW = Instant.parse("2026-11-27T10:00:00Z");
  private static final String CPT = "http://www.ama-assn.org/go/cpt";
  private final FhirClientStub fhir = new FhirClientStub();
  private final Clock fixed = Clock.fixed(NOW, ZoneOffset.UTC);
  private final CoverageRuleService rules = mock(CoverageRuleService.class);
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final PasSubscriptionService subscriptions = mock(PasSubscriptionService.class);
  private final PriorAuthReviewService service =
      new PriorAuthReviewService(
          fhir.client(),
          FHIR,
          new ClaimInquiryService(fhir.client(), FHIR, mock(AuditEventService.class), fixed),
          new PriorAuthReviewMapper(),
          new PriorAuthAdjudicator(rules),
          new SlaClock(fixed),
          new PriorAuthDecisionMetrics(FHIR, registry),
          mock(CdexRequestService.class),
          subscriptions,
          new MemberService(fhir.client(), new MemberMapper()));

  private Claim claim;
  private ClaimResponse response;

  @BeforeEach
  void setUp() {
    when(fhir.client().getServerBase()).thenReturn("http://localhost:8081/fhir");
    claim =
        new Claim()
            .setUse(Claim.Use.PREAUTHORIZATION)
            .setStatus(Claim.ClaimStatus.ACTIVE)
            .setPatient(new Reference("Patient/tony"));
    claim
        .addIdentifier()
        .setSystem("http://praxis.clinic/fhir/identifier/claim")
        .setValue("claim-1");
    claim
        .addItem()
        .setSequence(1)
        .setProductOrService(new CodeableConcept(new Coding(CPT, "93015", "Cardiac stress test")));
    fhir.givenStored(claim, "claim-1");

    response =
        new ClaimResponse()
            .setUse(ClaimResponse.Use.PREAUTHORIZATION)
            .setStatus(ClaimResponse.ClaimResponseStatus.ACTIVE)
            .setCreated(Date.from(NOW.minusSeconds(60)))
            .setOutcome(ClaimResponse.RemittanceOutcome.COMPLETE)
            .setRequest(new Reference("Claim/claim-1"))
            .setPatient(claim.getPatient().copy())
            .setPreAuthRef("PHP-PA-1");
    response.setId("ClaimResponse/response-1");
    response.getMeta().setVersionId("4");
    addAction(1, "A4");
    addAction(2, "A1");
    fhir.givenSearchResult(ClaimResponse.class, bundleOf(response));
    when(rules.findRule(CPT, "93015"))
        .thenReturn(
            new CoverageRule(
                CPT,
                "93015",
                "Cardiac stress test",
                true,
                true,
                null,
                List.of(
                    new ApprovalCriterion(
                        "exercise", ApprovalCriterion.Operator.EQUALS, "true", null)),
                false));
  }

  @Test
  void showsClaimLinesMatchedCriteriaAndOnlyEvidenceBelongingToThePatient() {
    QuestionnaireResponse qr = new QuestionnaireResponse().setSubject(claim.getPatient().copy());
    qr.addItem()
        .setLinkId("exercise")
        .setText("Exercise attempted")
        .addAnswer()
        .setValue(new BooleanType(true));
    DocumentReference document = new DocumentReference().setSubject(claim.getPatient().copy());
    document
        .addContent()
        .setAttachment(
            new Attachment()
                .setTitle("Stress report")
                .setContentType("application/pdf")
                .setSize(123));
    DocumentReference anotherPatient =
        new DocumentReference().setSubject(new Reference("Patient/other"));
    anotherPatient.addContent().setAttachment(new Attachment().setTitle("Other patient's report"));
    fhir.givenStored(qr, "qr");
    fhir.givenStored(document, "doc");
    fhir.givenStored(anotherPatient, "other");
    claim.addSupportingInfo().setValue(new Reference("QuestionnaireResponse/qr"));
    claim.addSupportingInfo().setValue(new Reference("DocumentReference/doc"));
    claim.addSupportingInfo().setValue(new Reference("DocumentReference/other"));
    claim
        .addSupportingInfo()
        .setValue(new Reference("https://example.org/fhir/DocumentReference/remote"));
    claim.addSupportingInfo().setValue(new Reference("DocumentReference/missing"));
    claim.addSupportingInfo().setValue(new Attachment().setTitle("Inline report"));

    PriorAuthReviewResponse review = service.review("claim-1");

    assertThat(review.pended()).isTrue();
    assertThat(review.lines())
        .singleElement()
        .satisfies(
            line -> {
              assertThat(line.service()).isEqualTo("Cardiac stress test");
              assertThat(line.rule().criteria())
                  .singleElement()
                  .satisfies(criterion -> assertThat(criterion.matched()).isTrue());
            });
    assertThat(review.answers())
        .containsExactly(
            new PriorAuthReviewResponse.Answer("exercise", "Exercise attempted", List.of("true")));
    assertThat(review.attachments())
        .containsExactly(
            new PriorAuthReviewResponse.Attachment("Stress report", "application/pdf", 123),
            new PriorAuthReviewResponse.Attachment("Inline report", null, null));
  }

  @Test
  void addsTheMemberDeadlineAndBreachState() {
    fhir.givenStored(member("tony", "PHP-10006"), "tony");
    fhir.givenSearchResult(
        Coverage.class,
        bundleOf(coverage("c1", "tony", Coverage.CoverageStatus.ACTIVE, "2025-11-09", null)));
    claim.addExtension(DECISION_DEADLINE, new DateTimeType(Date.from(NOW.minusSeconds(60))));

    PriorAuthReviewResponse review = service.review("claim-1");

    assertThat(review.member())
        .isEqualTo(
            new PriorAuthReviewResponse.Member(
                "tony",
                "PHP-10006",
                "Priya Nair",
                LocalDate.of(1985, 3, 14),
                GOLD_PLAN_NAME,
                "active"));
    assertThat(review.decisionDeadline()).isEqualTo(NOW.minusSeconds(60));
    assertThat(review.breached()).isTrue();
    assertThat(review.decision()).isEqualTo("pended");
  }

  @Test
  void showsNoMemberWhenTheClaimPatientIsNotOnFile() {
    claim.addExtension(DECISION_DEADLINE, new DateTimeType(Date.from(NOW.plusSeconds(60))));

    PriorAuthReviewResponse review = service.review("claim-1");

    assertThat(review.member()).isNull();
    assertThat(review.breached()).isFalse();
  }

  @Test
  void servesOnlyStoredAttachmentBytesWithASafeContentType() {
    claim
        .addSupportingInfo()
        .setValue(
            new Attachment()
                .setTitle("Treadmill referral letter")
                .setContentType("text/plain")
                .setData("note".getBytes(StandardCharsets.UTF_8)));
    claim
        .addSupportingInfo()
        .setValue(
            new Attachment()
                .setTitle("Page")
                .setContentType("text/html")
                .setData("<script>".getBytes(StandardCharsets.UTF_8)));
    claim.addSupportingInfo().setValue(new Attachment().setTitle("Link only"));

    assertThat(service.review("claim-1").attachments())
        .extracting(PriorAuthReviewResponse.Attachment::contentIndex)
        .containsExactly(0, 1, null);
    assertThat(service.attachment("claim-1", 0))
        .satisfies(
            content -> {
              assertThat(content.contentType()).isEqualTo("text/plain");
              assertThat(content.title()).isEqualTo("Treadmill referral letter");
              assertThat(content.data()).asString(StandardCharsets.UTF_8).isEqualTo("note");
            });
    assertThat(service.attachment("claim-1", 1).contentType())
        .isEqualTo("application/octet-stream");
    for (int index : new int[] {2, 3, -1}) {
      assertThatThrownBy(() -> service.attachment("claim-1", index))
          .isInstanceOf(ResourceNotFoundException.class);
    }
  }

  @ParameterizedTest
  @CsvSource({"APPROVE,A1,false", "DENY,A3,false", "PEND,A4,true"})
  void writesTheDecisionAndProvenanceInOneVersionAwareTransaction(
      Decision decision, String actionCode, boolean pended) {
    PriorAuthDecisionRequest request =
        decision == Decision.DENY
            ? new PriorAuthDecisionRequest(decision, "criteria", "Missing clinical rationale")
            : new PriorAuthDecisionRequest(decision, null, null);
    assertThat(service.decide("claim-1", request, "reviewer").pended()).isEqualTo(pended);
    verify(subscriptions, times(pended ? 0 : 1))
        .decisionMade(any(Claim.class), any(ClaimResponse.class));
    String outcome =
        switch (decision) {
          case APPROVE -> "approved";
          case DENY -> "denied";
          case PEND -> "pended";
        };
    assertThat(registry.get("payer.prior.auth.decisions").tag("outcome", outcome).counter().count())
        .isEqualTo(1);
    assertThat(fhir.transactions())
        .singleElement()
        .satisfies(
            transaction -> {
              assertThat(transaction.getEntry()).hasSize(3).allMatch(entry -> entry.hasFullUrl());
              assertThat(transaction.getEntryFirstRep().getRequest().getIfMatch())
                  .isEqualTo("W/\"4\"");
              ClaimResponse updated = (ClaimResponse) transaction.getEntryFirstRep().getResource();
              assertThat(reviewAction(updated.getItemFirstRep().getAdjudicationFirstRep()))
                  .isEqualTo(actionCode);
              assertThat(reviewAction(updated.getItem().get(1).getAdjudicationFirstRep()))
                  .isEqualTo("A1");
              assertThat(updated.getPreAuthRef()).isEqualTo("PHP-PA-1");
              var benefit =
                  (org.hl7.fhir.r4.model.ExplanationOfBenefit)
                      transaction.getEntry().getLast().getResource();
              assertThat(benefit.getDisposition()).isEqualTo(updated.getDisposition());
              assertThat(benefit.getPreAuthRef().getFirst().getValue()).isEqualTo("PHP-PA-1");
              assertThat(benefit.getPatient().getReference()).isEqualTo("Patient/tony");
              assertThat(transaction.getEntry().getLast().getRequest().getMethod())
                  .isEqualTo(Bundle.HTTPVerb.PUT);
              Provenance provenance = (Provenance) transaction.getEntry().get(1).getResource();
              assertThat(provenance.getAgentFirstRep().getWho().getIdentifier().getValue())
                  .isEqualTo("reviewer");
              assertThat(provenance.getTargetFirstRep().getReference())
                  .isEqualTo("ClaimResponse/response-1");
              assertThat(provenance.getRecorded().toInstant()).isEqualTo(NOW);
              if (decision == Decision.DENY) {
                assertThat(
                        updated.getItemFirstRep().getAdjudicationFirstRep().getReason().getText())
                    .isEqualTo("Missing clinical rationale");
                assertThat(provenance.getReasonFirstRep().getCodingFirstRep().getCode())
                    .isEqualTo("criteria");
              }
            });
  }

  @Test
  void aFailureNotifyingSubscribersDoesNotUndoTheDecision() {
    doThrow(new IllegalStateException("endpoint down"))
        .when(subscriptions)
        .decisionMade(any(Claim.class), any(ClaimResponse.class));

    PriorAuthReviewResponse decided =
        service.decide(
            "claim-1", new PriorAuthDecisionRequest(Decision.APPROVE, null, null), "reviewer");

    assertThat(decided.pended()).isFalse();
    assertThat(fhir.transactions()).hasSize(1);
  }

  @Test
  void publishesADecisionForAStoredClaimWithoutAnIdentifier() {
    claim.getIdentifier().clear();

    service.decide(
        "claim-1", new PriorAuthDecisionRequest(Decision.APPROVE, null, null), "reviewer");

    var resource = fhir.transactions().getFirst().getEntry().getLast().getResource();
    assertThat(resource).isInstanceOf(org.hl7.fhir.r4.model.ExplanationOfBenefit.class);
  }

  @Test
  void rejectsFinalDecisionsAndConcurrentChanges() {
    fhir.givenTransactionResult(
        () -> {
          throw new PreconditionFailedException("new version");
        });
    var request = new PriorAuthDecisionRequest(Decision.APPROVE, null, null);
    assertThatThrownBy(() -> service.decide("claim-1", request, "reviewer"))
        .isInstanceOf(PriorAuthConflictException.class);

    response.getItem().removeFirst();
    fhir.givenSearchResult(ClaimResponse.class, bundleOf(response));
    assertThatThrownBy(() -> service.decide("claim-1", request, "reviewer"))
        .isInstanceOf(PriorAuthConflictException.class);
    assertThat(fhir.transactions()).hasSize(1);
    assertThat(
            registry.get("payer.prior.auth.decisions").tag("outcome", "approved").counter().count())
        .isZero();
  }

  @Test
  void excludesOtherClaims() {
    claim.setUse(Claim.Use.CLAIM);
    assertThatThrownBy(() -> service.review("claim-1"))
        .isInstanceOf(ResourceNotFoundException.class);
    assertThatThrownBy(() -> service.review("absent"))
        .isInstanceOf(ResourceNotFoundException.class);
  }

  private void addAction(int sequence, String code) {
    response
        .addItem()
        .setItemSequence(sequence)
        .addAdjudication()
        .addExtension()
        .setUrl(REVIEW_ACTION)
        .addExtension(
            REVIEW_ACTION_CODE,
            new CodeableConcept(new Coding(X12_REVIEW_ACTION_SYSTEM, code, null)));
  }

  private static String reviewAction(ClaimResponse.AdjudicationComponent adjudication) {
    var action =
        (CodeableConcept)
            adjudication
                .getExtensionByUrl(REVIEW_ACTION)
                .getExtensionByUrl(REVIEW_ACTION_CODE)
                .getValue();
    return action.getCodingFirstRep().getCode();
  }
}
