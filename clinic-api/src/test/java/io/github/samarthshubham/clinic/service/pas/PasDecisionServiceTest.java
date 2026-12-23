package io.github.samarthshubham.clinic.service.pas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.context.FhirContext;
import io.github.samarthshubham.clinic.client.PasInquiryClient;
import io.github.samarthshubham.clinic.client.PayerApiException;
import io.github.samarthshubham.clinic.dto.ClinicianAlert;
import io.github.samarthshubham.clinic.dto.PriorAuthResponse;
import io.github.samarthshubham.clinic.dto.PriorAuthResponse.Status;
import io.github.samarthshubham.clinic.exception.PasSubmissionUnavailableException;
import io.github.samarthshubham.clinic.service.Notifier;
import io.github.samarthshubham.clinic.support.FhirClientStub;
import io.github.samarthshubham.clinic.support.GoldenFhir;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Claim;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Flag;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Task;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PasDecisionServiceTest {

  private static final FhirContext FHIR = FhirContext.forR4Cached();
  private final FhirClientStub fhir = new FhirClientStub();
  private final PasInquiryClient client = mock(PasInquiryClient.class);
  private final Notifier notifier = mock(Notifier.class);
  private final ExecutorService executor = Executors.newCachedThreadPool();
  private static final Instant SUBMITTED = Instant.parse("2026-08-20T15:15:00Z");
  private static final Instant STANDARD_DUE = Instant.parse("2026-08-27T15:15:00Z");
  private final PasDecisionService service = serviceAt(SUBMITTED.plusSeconds(3600));
  private final PasDecisionService afterDue = serviceAt(STANDARD_DUE.plusSeconds(60));

  @AfterEach
  void stopExecutor() {
    executor.shutdownNow();
  }

  @Test
  void mergesNotificationsReceivedDuringARefreshIntoOneMoreRefresh() throws Exception {
    fhir.givenSearchResult(Bundle.class, searchPage(trackPended()));
    var inquiring = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    when(client.inquire(any(Bundle.class)))
        .thenAnswer(
            invocation -> {
              inquiring.countDown();
              release.await(30, TimeUnit.SECONDS);
              return Optional.empty();
            });
    CompletableFuture.runAsync(service::requestRefresh, executor);
    assertThat(inquiring.await(5, TimeUnit.SECONDS)).isTrue();

    CompletableFuture.runAsync(
            () -> {
              for (int notification = 0; notification < 5; notification++) {
                service.requestRefresh();
              }
            },
            executor)
        .get(5, TimeUnit.SECONDS);
    release.countDown();
    executor.shutdown();

    assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
    verify(client, times(2)).inquire(any(Bundle.class));
  }

  @Test
  void doublesThePollDelayForAnUndecidedRecordUpToTheMaximum() {
    fhir.givenSearchResult(Bundle.class, searchPage(trackPended()));
    var clock = new MutableClock(SUBMITTED);
    var polling = serviceWith("secret", clock);
    polling.pollDue();
    verify(client).inquire(any(Bundle.class));

    int checks = 1;
    for (int minutes : new int[] {1, 2, 4, 8, 16, 32, 60, 60}) {
      clock.advance(Duration.ofMinutes(minutes).minusSeconds(1));
      polling.pollDue();
      verify(client, times(checks)).inquire(any(Bundle.class));
      clock.advance(Duration.ofSeconds(1));
      polling.pollDue();
      verify(client, times(++checks)).inquire(any(Bundle.class));
    }
  }

  @Test
  void checksAnUndecidedRecordJustBeforeAndJustAfterItsDueTime() {
    fhir.givenSearchResult(Bundle.class, searchPage(trackPended()));
    var clock = new MutableClock(STANDARD_DUE.minus(Duration.ofMinutes(20)));
    var polling = serviceWith("secret", clock);
    var checkedAt = new ArrayList<Instant>();
    when(client.inquire(any(Bundle.class)))
        .thenAnswer(
            invocation -> {
              checkedAt.add(clock.instant());
              return Optional.empty();
            });

    for (int minute = 0; minute <= 22; minute++) {
      polling.pollDue();
      clock.advance(Duration.ofMinutes(1));
    }

    assertThat(checkedAt)
        .anySatisfy(
            check ->
                assertThat(check)
                    .isBetween(STANDARD_DUE.minus(Duration.ofMinutes(2)), STANDARD_DUE));
    verify(notifier).send(any(ClinicianAlert.class));
  }

  @Test
  void aNotificationChecksARecordThatIsNotYetDueForPolling() {
    fhir.givenSearchResult(Bundle.class, searchPage(trackPended()));
    service.pollDue();

    service.refreshPending();

    verify(client, times(2)).inquire(any(Bundle.class));
  }

  @Test
  void validatesWebhookSecretWithNoDefaultForAnUnconfiguredDeployment() {
    assertThat(service.isTrustedWebhookSecret("secret")).isTrue();
    assertThat(service.isTrustedWebhookSecret("wrong")).isFalse();
    assertThat(service.isTrustedWebhookSecret(null)).isFalse();
    assertThat(serviceWith("", Clock.systemUTC()).isTrustedWebhookSecret("")).isFalse();
  }

  @Test
  void keepsOnlyTheResourcesNeededToQueryTheOriginalAuthorization() throws IOException {
    Bundle stored = trackPended();
    Bundle inquiry = (Bundle) stored.getEntryFirstRep().getResource();
    Claim claim = PasInquiryRequest.claim(inquiry);

    assertThat(stored.getIdentifier().getSystem()).isEqualTo(PasDecisionService.RECORD_SYSTEM);
    assertThat(fhir.conditionalCreates())
        .containsExactly(
            "Bundle?identifier="
                + PasDecisionService.RECORD_SYSTEM
                + "|"
                + stored.getIdentifier().getValue());
    assertThat(inquiry.getEntry())
        .extracting(entry -> entry.getResource().fhirType())
        .containsExactly("Claim", "Organization", "Organization", "Patient", "Coverage");
    assertThat(claim.getMeta().getProfile().getFirst().getValue())
        .isEqualTo(PasInquiryRequest.PAS + "profile-claim-inquiry");
    assertThat(claim.getRelatedFirstRep().getReference().getValue()).startsWith("PX-PA-");
    assertThat(claim.getIdentifierFirstRep().getValue())
        .isNotEqualTo(claim.getRelatedFirstRep().getReference().getValue());
    assertThat(inquiry.getIdentifier().getValue())
        .isEqualTo(claim.getIdentifierFirstRep().getValue());
    assertThat(claim.hasItem()).isFalse();
    assertThat(claim.hasSupportingInfo()).isFalse();
    Path output = Path.of("target/fhir-out/pas/clinic-inquiry-request.json");
    Files.createDirectories(output.getParent());
    Files.writeString(
        output, FHIR.newJsonParser().setPrettyPrint(true).encodeResourceToString(inquiry) + "\n");
  }

  @Test
  void rejectsAnInitialResponseForAnotherPatient() {
    var initial = response("pas/response-pended.json");
    initial.setPatient(new Reference("Patient/different"));

    assertThatThrownBy(() -> service.track(bundle("pas/request-polysomnography.json"), initial))
        .isInstanceOf(PasSubmissionUnavailableException.class);
    assertThat(fhir.created()).isEmpty();
  }

  @Test
  void appliesFinalPayerDecisionAndNotifiesExactlyOnce() {
    Bundle tracked = trackPended();
    when(client.inquire(any(Bundle.class))).thenReturn(Optional.of(approval()));
    fhir.givenSearchResult(Bundle.class, searchPage(tracked));

    service.refreshPending();
    fhir.givenSearchResult(Bundle.class, searchPage((Bundle) fhir.updated().getFirst()));
    service.refreshPending();

    assertThat(fhir.updated())
        .singleElement()
        .isInstanceOfSatisfying(
            Bundle.class,
            record -> {
              var saved = (ClaimResponse) record.getEntry().get(1).getResource();
              assertThat(saved.getPreAuthRef()).isEqualTo("PHP-PA-A6041E2F");
              assertThat(saved.getDisposition()).isEqualTo("Approved");
            });
    var capture = ArgumentCaptor.forClass(Bundle.class);
    verify(client).inquire(capture.capture());
    assertThat(PasInquiryRequest.claim(capture.getValue()).getIdentifierFirstRep().getValue())
        .isNotEqualTo(
            PasInquiryRequest.claim((Bundle) tracked.getEntryFirstRep().getResource())
                .getIdentifierFirstRep()
                .getValue());
    verify(notifier)
        .send(
            new ClinicianAlert(
                "Patient/gerald-horton",
                "Bundle/submission-1",
                "Prior authorization approved, auth #PHP-PA-A6041E2F",
                ClinicianAlert.Kind.PRIOR_AUTH_DECISION));
  }

  @Test
  void keepsTheRecordPendingWhenADecisionIsAbsentPendedStaleOrMismatched() {
    var wrongPatient =
        approval().setPatient(new Reference("https://wrong.test/fhir/Patient/gerald-horton"));
    var wrongAuthorization = approval().setPreAuthRef("wrong-reference");
    var stale = approval();
    stale.getCreatedElement().setValueAsString("2020-01-01");
    when(client.inquire(any(Bundle.class)))
        .thenReturn(
            Optional.empty(),
            Optional.of(response("pas/response-pended.json")),
            Optional.of(wrongPatient),
            Optional.of(wrongAuthorization),
            Optional.of(stale));
    fhir.givenSearchResult(Bundle.class, searchPage(trackPended()));

    for (int attempt = 0; attempt < 5; attempt++) {
      service.refreshPending();
    }

    verify(client, times(5)).inquire(any(Bundle.class));
    verifyNoInteractions(notifier);
    assertThat(fhir.updated()).isEmpty();
  }

  @Test
  void matchesAnAbsoluteReplyAfterHapiMakesStoredReferencesRelative() {
    Bundle tracked = trackPended();
    Claim claim = PasInquiryRequest.claim((Bundle) tracked.getEntryFirstRep().getResource());
    ClaimResponse decision =
        approval()
            .setPatient(claim.getPatient().copy())
            .setRequestor(claim.getProvider().copy())
            .setInsurer(claim.getInsurer().copy());
    ClaimResponse storedResponse = (ClaimResponse) tracked.getEntry().get(1).getResource();
    List.of(
            claim.getPatient(),
            claim.getProvider(),
            claim.getInsurer(),
            storedResponse.getPatient(),
            storedResponse.getRequestor(),
            storedResponse.getInsurer())
        .forEach(
            reference ->
                reference.setReference(
                    reference.getReferenceElement().toUnqualifiedVersionless().getValue()));
    fhir.givenSearchResult(Bundle.class, searchPage(tracked));
    when(client.inquire(any(Bundle.class))).thenReturn(Optional.of(decision));

    service.refreshPending();

    assertThat(fhir.updated()).hasSize(1);
    verify(notifier).send(any(ClinicianAlert.class));
  }

  @Test
  void aLaterPollRecoversFromInquiryAndNotificationFailures() {
    fhir.givenSearchResult(Bundle.class, searchPage(trackPended()));
    when(client.inquire(any(Bundle.class)))
        .thenThrow(new PayerApiException("offline"))
        .thenReturn(Optional.of(approval()));
    doThrow(new IllegalStateException("Inbox unavailable"))
        .doNothing()
        .when(notifier)
        .send(any(ClinicianAlert.class));

    service.refreshPending();
    service.refreshPending();
    assertThat(fhir.updated()).isEmpty();

    service.refreshPending();
    assertThat(fhir.updated()).hasSize(1);
    verify(notifier, times(2)).send(any(ClinicianAlert.class));
  }

  @Test
  void listsOnlyMatchingPatientsAndUsesTheCurrentDecision() {
    Bundle tracked = trackPended();
    fhir.givenSearchResult(Bundle.class, searchPage(tracked));
    var expected =
        new PriorAuthResponse(
            "0001",
            Status.PENDED,
            null,
            null,
            null,
            STANDARD_DUE.atOffset(ZoneOffset.UTC),
            "Praxis Health Plan");
    assertThat(service.listByPatient("gerald-horton")).containsExactly(expected);
    fhir.givenSearchResult(Bundle.class, searchPage(tracked));
    assertThat(service.listByPatient("other-patient")).isEmpty();
    fhir.givenSearchResult(Bundle.class, searchPage(tracked));
    assertThat(service.findByOrder(expected.orderId())).contains(expected);
  }

  @Test
  void matchesDocumentRequestsToTheStoredMemberProviderAndAuthorization() {
    Bundle stored = trackPended();
    var response = (ClaimResponse) stored.getEntry().get(1).getResource();
    String request = response.getPreAuthRef() + "-documents";
    fhir.givenSearchResult(Bundle.class, searchPage(stored));
    assertThat(service.documentRequestPatient("PX-PA-0001", request, "PHP-10003", "1987654328"))
        .contains("Patient/gerald-horton");
    assertThat(service.documentRequestPatient("PX-PA-0001", request, "other-member", "1987654328"))
        .isEmpty();
    assertThat(service.documentRequestPatient("PX-PA-0001", request, "PHP-10003", "wrong-provider"))
        .isEmpty();
    assertThat(
            service.documentRequestPatient(
                "PX-PA-0001", "another-request", "PHP-10003", "1987654328"))
        .isEmpty();
    assertThat(service.documentRequestPatient("PX-PA-other", request, "PHP-10003", "1987654328"))
        .isEmpty();

    fhir.givenSearchResult(
        Task.class, FhirClientStub.bundleOf(new Task().setStatus(Task.TaskStatus.REQUESTED)));
    assertThat(service.findByOrder("0001").orElseThrow().status())
        .isEqualTo(Status.DOCUMENTS_REQUESTED);
    assertThat(service.listByPatient("gerald-horton").getFirst().status())
        .isEqualTo(Status.DOCUMENTS_REQUESTED);
  }

  @Test
  void listsAuthorizationsByOrderWithoutAskingThePayer() {
    fhir.givenSearchResult(Bundle.class, searchPage(trackPended()));

    var authorization = service.authorizationsByOrder().get("0001");

    assertThat(authorization.patientId()).isEqualTo("gerald-horton");
    assertThat(authorization.response().status()).isEqualTo(Status.PENDED);
    assertThat(authorization.documentRequestAlertId()).isNull();
    assertThat(authorization.documentsRequestedOn()).isNull();
    assertThat(fhir.searchCount(Task.class)).isEqualTo(1);
    verifyNoInteractions(client);
  }

  @Test
  void marksOrdersWithARequestedDocumentAndItsInboxAlert() {
    Bundle stored = trackPended();
    String key =
        ((ClaimResponse) stored.getEntry().get(1).getResource()).getPreAuthRef() + "-documents";
    fhir.givenSearchResult(Bundle.class, searchPage(stored));
    Task task = new Task().setStatus(Task.TaskStatus.REQUESTED);
    task.addIdentifier().setSystem(CdexTaskService.REQUEST_SYSTEM).setValue(key);
    fhir.givenSearchResult(Task.class, FhirClientStub.bundleOf(task));
    Flag flag = new Flag();
    flag.setId("flag-1");
    flag.addIdentifier()
        .setValue(UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString());
    flag.getPeriod().setStart(Date.from(SUBMITTED));
    fhir.givenSearchResult(Flag.class, FhirClientStub.bundleOf(flag));

    var authorization = service.authorizationsByOrder().get("0001");

    assertThat(authorization.response().status()).isEqualTo(Status.DOCUMENTS_REQUESTED);
    assertThat(authorization.response().decisionDueAt()).isNotNull();
    assertThat(authorization.documentRequestAlertId()).isEqualTo("flag-1");
    assertThat(authorization.documentsRequestedOn()).isEqualTo(LocalDate.of(2026, 8, 20));
  }

  @Test
  void savesAnInitialFinalDecisionAndRaisesItsInboxEntryOnce() {
    PriorAuthResponse result =
        service.track(bundle("pas/request-polysomnography.json"), approval());
    assertThat(result.status()).isEqualTo(Status.APPROVED);
    assertThat(result.authorizationNumber()).isEqualTo("PHP-PA-A6041E2F");
    Bundle stored = (Bundle) fhir.created().getFirst();
    stored.setId("submission-1");
    fhir.givenSearchResult(Bundle.class, searchPage(stored));
    service.refreshPending();
    fhir.givenSearchResult(Bundle.class, searchPage((Bundle) fhir.updated().getFirst()));
    service.refreshPending();
    verifyNoInteractions(client);
    verify(notifier).send(any(ClinicianAlert.class));
  }

  @Test
  void reportsSubmittedForAnAcknowledgmentWithoutAReviewActionOrAuthorizationNumber() {
    ClaimResponse receipt = response("pas/response-pended.json");
    receipt.getItem().clear();
    receipt.setPreAuthRef(null);
    PriorAuthResponse result = service.track(bundle("pas/request-polysomnography.json"), receipt);
    assertThat(result.status()).isEqualTo(Status.SUBMITTED);
    assertThat(result.authorizationNumber()).isNull();
  }

  @Test
  void computesTheDecisionDueTimeFromTheSubmittedClaimLikeThePayer() {
    PriorAuthResponse standard =
        service.track(
            bundle("pas/request-polysomnography.json"), response("pas/response-pended.json"));
    assertThat(standard.decisionDueAt()).isEqualTo(STANDARD_DUE.atOffset(ZoneOffset.UTC));
    assertThat(((Bundle) fhir.created().getFirst()).getTimestamp().toInstant())
        .isEqualTo(SUBMITTED);

    Bundle expedited = bundle("pas/request-polysomnography.json");
    ((Claim) expedited.getEntryFirstRep().getResource())
        .setPriority(
            new CodeableConcept()
                .addCoding(
                    new org.hl7.fhir.r4.model.Coding(
                        "http://terminology.hl7.org/CodeSystem/processpriority", "stat", null)));
    assertThat(service.track(expedited, response("pas/response-pended.json")).decisionDueAt())
        .isEqualTo(OffsetDateTime.parse("2026-08-23T15:15:00Z"));

    assertThat(service.track(bundle("pas/request-polysomnography.json"), approval()))
        .extracting(PriorAuthResponse::decisionDueAt)
        .isNull();
  }

  @Test
  void fallsBackToTheInquiryTimeForARecordWithoutASubmissionTime() {
    Bundle tracked = trackPended();
    tracked.setTimestamp(null);
    var inquiryClaim = PasInquiryRequest.claim((Bundle) tracked.getEntryFirstRep().getResource());
    inquiryClaim.getCreatedElement().setValueAsString("2026-08-21T09:00:00Z");
    fhir.givenSearchResult(Bundle.class, searchPage(tracked));

    assertThat(service.listByPatient("gerald-horton").getFirst().decisionDueAt())
        .isEqualTo(OffsetDateTime.parse("2026-08-28T09:00:00Z"));
  }

  @Test
  void raisesOneOverdueAlertWhenThePendedRequestPassesItsDueTime() {
    Bundle tracked = trackPended();
    when(client.inquire(any(Bundle.class)))
        .thenReturn(Optional.of(response("pas/response-pended.json")));
    fhir.givenSearchResult(Bundle.class, searchPage(tracked));

    afterDue.refreshPending();
    Bundle tagged = (Bundle) fhir.updated().getFirst();
    fhir.givenSearchResult(Bundle.class, searchPage(tagged));
    afterDue.refreshPending();

    verify(notifier)
        .send(
            new ClinicianAlert(
                "Patient/gerald-horton",
                "Bundle/submission-1",
                "Prior authorization decision overdue",
                ClinicianAlert.Kind.PRIOR_AUTH_DECISION_OVERDUE));
    assertThat(fhir.updated()).hasSize(1);
    assertThat(tagged.getMeta().getTag(PasDecisionService.RECORD_SYSTEM, "deadline-alerted"))
        .isNotNull();
    assertThat(tagged.getEntry().get(1).getResource()).isInstanceOf(ClaimResponse.class);
  }

  @Test
  void raisesTheOverdueAlertWhileThePayerIsUnreachable() {
    fhir.givenSearchResult(Bundle.class, searchPage(trackPended()));
    when(client.inquire(any(Bundle.class))).thenThrow(new PayerApiException("offline"));

    afterDue.refreshPending();

    verify(notifier).send(any(ClinicianAlert.class));
    assertThat(fhir.updated()).hasSize(1);
  }

  @Test
  void raisesNoOverdueAlertOnceTheDecisionHasArrived() {
    Bundle tracked = trackPended();
    when(client.inquire(any(Bundle.class))).thenReturn(Optional.of(approval()));
    fhir.givenSearchResult(Bundle.class, searchPage(tracked));

    afterDue.refreshPending();
    fhir.givenSearchResult(Bundle.class, searchPage((Bundle) fhir.updated().getFirst()));
    afterDue.refreshPending();

    var alerts = ArgumentCaptor.forClass(ClinicianAlert.class);
    verify(notifier).send(alerts.capture());
    assertThat(alerts.getValue().kind()).isEqualTo(ClinicianAlert.Kind.PRIOR_AUTH_DECISION);
  }

  private PasDecisionService serviceAt(Instant now) {
    return serviceWith("secret", Clock.fixed(now, ZoneOffset.UTC));
  }

  private PasDecisionService serviceWith(String secret, Clock clock) {
    return new PasDecisionService(
        fhir.client(),
        client,
        List.of(notifier),
        secret,
        executor::execute,
        Duration.ofMinutes(1),
        Duration.ofHours(1),
        clock);
  }

  private Bundle trackPended() {
    service.track(bundle("pas/request-polysomnography.json"), response("pas/response-pended.json"));
    Bundle record = (Bundle) fhir.created().getFirst();
    record.setId("submission-1");
    return record;
  }

  private static final class MutableClock extends Clock {
    private Instant now;

    private MutableClock(Instant now) {
      this.now = now;
    }

    private void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public Instant instant() {
      return now;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }
  }

  private static Bundle searchPage(Bundle record) {
    Bundle result = new Bundle().setType(Bundle.BundleType.SEARCHSET);
    result.addEntry().setResource(record);
    return result;
  }

  private static ClaimResponse approval() {
    Parameters answer =
        FHIR.newJsonParser()
            .parseResource(Parameters.class, GoldenFhir.read("pas/inquire-response.json"));
    return (ClaimResponse)
        ((Bundle) answer.getParameterFirstRep().getResource()).getEntryFirstRep().getResource();
  }

  private static ClaimResponse response(String fixture) {
    return (ClaimResponse) bundle(fixture).getEntryFirstRep().getResource();
  }

  private static Bundle bundle(String fixture) {
    return FHIR.newJsonParser().parseResource(Bundle.class, GoldenFhir.read(fixture));
  }
}
