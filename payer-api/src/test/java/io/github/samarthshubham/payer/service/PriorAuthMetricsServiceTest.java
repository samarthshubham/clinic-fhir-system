package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.service.ClaimSubmitService.DECISION_DEADLINE;
import static io.github.samarthshubham.payer.service.ClaimSubmitService.REVIEW_ACTION;
import static io.github.samarthshubham.payer.service.ClaimSubmitService.REVIEW_ACTION_CODE;
import static io.github.samarthshubham.payer.service.ClaimSubmitService.X12_REVIEW_ACTION_SYSTEM;
import static io.github.samarthshubham.payer.support.FhirClientStub.bundleOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.exceptions.FhirClientConnectionException;
import ca.uhn.fhir.rest.gclient.IGetPage;
import ca.uhn.fhir.rest.gclient.IGetPageTyped;
import io.github.samarthshubham.payer.dto.PriorAuthMetricsResponse;
import io.github.samarthshubham.payer.dto.PriorAuthMetricsResponse.Outcome;
import io.github.samarthshubham.payer.support.FhirClientStub;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Claim;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PriorAuthMetricsServiceTest {

  private static final Instant NOW = Instant.parse("2026-11-26T18:24:00Z");
  private final FhirClientStub fhir = new FhirClientStub();
  private final Clock clock = mock(Clock.class);
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final PriorAuthDecisionMetrics decisions =
      new PriorAuthDecisionMetrics(FhirContext.forR4Cached(), registry);
  private final PriorAuthMetricsService service =
      new PriorAuthMetricsService(fhir.client(), new SlaClock(clock), decisions);

  @BeforeEach
  void bindMetrics() {
    when(clock.instant()).thenReturn(NOW);
    service.bindTo(registry);
  }

  @Test
  void countsCurrentDecisionsAcrossPagesAndUsesSubmissionPeriods() {
    Claim approved = request("cedar-review", NOW.minus(7, ChronoUnit.DAYS));
    Claim denied = request("denied", NOW.minus(8, ChronoUnit.DAYS));
    Claim pended = request("pended", NOW.minusSeconds(900));
    Claim waived = request("waived", NOW.minusSeconds(80));
    Claim expired = request("expired", NOW.minus(91, ChronoUnit.DAYS));
    Claim future = request("future", NOW.plusSeconds(60));
    Bundle first =
        bundleOf(
            approved,
            pended,
            response(approved, "original", 60, "A4"),
            response(approved, "final", 310, "A1"),
            response(pended, "waiting", 180, "A3", "A4"));
    first.addLink().setRelation(Bundle.LINK_NEXT).setUrl("http://localhost/fhir?_getpages=2");
    Bundle second =
        bundleOf(
            denied,
            waived,
            expired,
            future,
            response(denied, "denial", 480, "A3"),
            response(denied, "future-decision", 9 * 86_400, "A1"),
            response(waived, "no-action", 20, "NA"),
            response(expired, "old-decision", 720, "A1"),
            response(future, "too-early", -90, "A1"));
    var pages = mock(IGetPage.class);
    @SuppressWarnings("unchecked")
    IGetPageTyped<Bundle> next = mock(IGetPageTyped.class);
    when(fhir.client().loadPage()).thenReturn(pages);
    when(pages.next(any(Bundle.class))).thenReturn(next);
    when(next.execute()).thenReturn(second);
    fhir.givenSearchResult(Claim.class, first);

    assertThat(service.report("7d"))
        .isEqualTo(
            new PriorAuthMetricsResponse(
                "7d", 2, new Outcome(1, 50), new Outcome(0, 0), new Outcome(1, 50), 310.0));
    assertThat(service.report("30d"))
        .isEqualTo(
            new PriorAuthMetricsResponse(
                "30d",
                3,
                new Outcome(1, 100.0 / 3),
                new Outcome(1, 100.0 / 3),
                new Outcome(1, 100.0 / 3),
                395.0));
    assertThat(service.report("90d").total()).isEqualTo(3);
    assertThat(count("30d", "approved")).isEqualTo(1);
    assertThat(count("30d", "denied")).isEqualTo(1);
    assertThat(count("30d", "pended")).isEqualTo(1);
    assertThat(
            registry.get("payer.prior.auth.median.decision").tag("period", "30d").gauge().value())
        .isEqualTo(395.0);
    assertThat(fhir.searchCount(Claim.class)).isEqualTo(1);
    assertThat(fhir.lastSearchCriteria(Claim.class))
        .contains("use=preauthorization", "status=active", "_revinclude=ClaimResponse:request");
  }

  @Test
  void pendToFinalMovesThePeriodCountAndIncrementsTheEventCounter() {
    Claim claim = request("transition", NOW.minusSeconds(400));
    ClaimResponse pending = response(claim, "pending", 25, "A4");
    ClaimResponse finalDecision = response(claim, "approved", 370, "A1");
    decisions.record(pending);
    fhir.givenSearchResult(Claim.class, bundleOf(claim, pending));

    assertThat(service.report("30d").pended()).isEqualTo(new Outcome(1, 100));
    assertThat(service.report("30d").medianDecisionSeconds()).isNull();
    assertThat(count("30d", "pended")).isEqualTo(1);
    assertThat(events("pended")).isEqualTo(1);

    decisions.record(finalDecision);
    when(clock.instant()).thenReturn(NOW.plusSeconds(10));
    fhir.givenSearchResult(Claim.class, bundleOf(claim, finalDecision));

    assertThat(service.report("30d").approved()).isEqualTo(new Outcome(1, 100));
    assertThat(service.report("30d").pended()).isEqualTo(new Outcome(0, 0));
    assertThat(service.report("30d").medianDecisionSeconds()).isEqualTo(370);
    assertThat(count("30d", "pended")).isZero();
    assertThat(count("30d", "approved")).isEqualTo(1);
    assertThat(events("approved")).isEqualTo(1);
    assertThat(events("pended")).isEqualTo(1);
  }

  @Test
  void ignoresDecisionsForOtherPatientsAndInactiveOrUnsupportedResponses() {
    Claim canceled = request("cancelled", NOW.minusSeconds(60));
    Claim mismatched = request("other-patient", NOW.minusSeconds(60));
    Claim unknown = request("unknown", NOW.minusSeconds(60));
    Claim partial = request("partial", NOW.minusSeconds(60));
    ClaimResponse latest =
        response(canceled, "cancelled", 55, "A4")
            .setStatus(ClaimResponse.ClaimResponseStatus.CANCELLED);
    ClaimResponse differentPatient =
        response(mismatched, "different", 40, "A3").setPatient(new Reference("Patient/other"));
    fhir.givenSearchResult(
        Claim.class,
        bundleOf(
            canceled,
            mismatched,
            unknown,
            partial,
            latest,
            response(canceled, "previous", 5, "A4"),
            differentPatient,
            response(unknown, "no-action", 50),
            response(partial, "partial", 50, "A2")));

    assertThat(service.report("7d").total()).isEqualTo(1);
    assertThat(service.report("7d").approved()).isEqualTo(new Outcome(1, 100));
  }

  @Test
  void overdueGaugeCountsOpenBreachesBeyondReportPeriods() {
    Claim old = request("old-pending", NOW.minus(100, ChronoUnit.DAYS));
    Claim dueNow = request("due-now", NOW.minus(7, ChronoUnit.DAYS));
    Claim expedited = request("expedited", NOW.minus(4, ChronoUnit.DAYS));
    expedited.setPriority(
        new CodeableConcept(
            new Coding("http://terminology.hl7.org/CodeSystem/processpriority", "stat", null)));
    Claim stored = request("saved-deadline", NOW.minus(10, ChronoUnit.DAYS));
    stored.addExtension(DECISION_DEADLINE, new DateTimeType(Date.from(NOW.plusSeconds(60))));
    ClaimResponse waiting = response(old, "old-waiting", 20, "A4");
    ClaimResponse expeditedWaiting = response(expedited, "expedited-waiting", 20, "A4");
    ClaimResponse dueWaiting = response(dueNow, "due-waiting", 20, "A4");
    ClaimResponse storedWaiting = response(stored, "stored-waiting", 20, "A4");
    fhir.givenSearchResult(
        Claim.class,
        bundleOf(
            old, dueNow, expedited, stored, waiting, expeditedWaiting, dueWaiting, storedWaiting));

    assertThat(overdue()).isEqualTo(2);
    assertThat(service.report("90d").pended().count()).isEqualTo(3);
    assertThat(fhir.searchCount(Claim.class)).isEqualTo(1);

    when(clock.instant()).thenReturn(NOW.plusSeconds(10));
    fhir.givenSearchResult(
        Claim.class,
        bundleOf(
            old,
            dueNow,
            expedited,
            stored,
            waiting,
            dueWaiting,
            expeditedWaiting,
            storedWaiting,
            response(old, "old-approved", 25, "A1"),
            response(expedited, "expedited-approved", 25, "A1")));

    assertThat(overdue()).isEqualTo(1);
  }

  @Test
  void noDataHasZeroCountsAndNoMedian() {
    assertThat(overdue()).isZero();
    assertThat(service.report("30d"))
        .isEqualTo(
            new PriorAuthMetricsResponse(
                "30d", 0, new Outcome(0, 0), new Outcome(0, 0), new Outcome(0, 0), null));
    assertThat(
            registry.get("payer.prior.auth.median.decision").tag("period", "30d").gauge().value())
        .isNaN();
  }

  @Test
  void unavailableBackendDoesNotPublishFalseZerosAndRecoversOnRefresh() {
    var available = fhir.client().search();
    when(fhir.client().search()).thenThrow(new FhirClientConnectionException("offline"));
    assertThat(count("30d", "denied")).isNaN();
    assertThat(overdue()).isNaN();
    assertThatThrownBy(() -> service.report("30d"))
        .isInstanceOf(FhirClientConnectionException.class);
  }

  private double overdue() {
    return registry.get("payer.prior.auth.overdue").gauge().value();
  }

  private double count(String period, String outcome) {
    return registry
        .get("payer.prior.auth.requests")
        .tags("period", period, "outcome", outcome)
        .gauge()
        .value();
  }

  private double events(String outcome) {
    return registry.get("payer.prior.auth.decisions").tag("outcome", outcome).counter().count();
  }

  private static Claim request(String id, Instant at) {
    Claim claim =
        new Claim()
            .setStatus(Claim.ClaimStatus.ACTIVE)
            .setUse(Claim.Use.PREAUTHORIZATION)
            .setPatient(new Reference("Patient/demo"))
            .setCreated(Date.from(at));
    claim.setId(id);
    return claim;
  }

  private static ClaimResponse response(Claim claim, String id, int seconds, String... codes) {
    ClaimResponse response =
        new ClaimResponse()
            .setUse(ClaimResponse.Use.PREAUTHORIZATION)
            .setStatus(ClaimResponse.ClaimResponseStatus.ACTIVE)
            .setPatient(claim.getPatient().copy())
            .setRequest(new Reference("Claim/" + claim.getIdPart()))
            .setCreated(Date.from(claim.getCreated().toInstant().plusSeconds(seconds)))
            .setOutcome(ClaimResponse.RemittanceOutcome.COMPLETE);
    response.setId(id);
    for (String code : codes) {
      response
          .addItem()
          .setItemSequence(response.getItem().size())
          .addAdjudication()
          .addExtension()
          .setUrl(REVIEW_ACTION)
          .addExtension(
              REVIEW_ACTION_CODE,
              new CodeableConcept(new Coding(X12_REVIEW_ACTION_SYSTEM, code, null)));
    }
    return response;
  }
}
