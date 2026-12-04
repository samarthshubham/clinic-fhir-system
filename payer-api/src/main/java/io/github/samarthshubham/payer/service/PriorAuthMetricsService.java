package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.service.ClaimSubmitService.sameReference;
import static io.github.samarthshubham.payer.service.PriorAuthDecisionMetrics.Outcome.APPROVED;
import static io.github.samarthshubham.payer.service.PriorAuthDecisionMetrics.Outcome.DENIED;
import static io.github.samarthshubham.payer.service.PriorAuthDecisionMetrics.Outcome.PENDED;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import io.github.samarthshubham.payer.dto.PriorAuthMetricsResponse;
import io.github.samarthshubham.payer.mapper.PageMapper;
import io.github.samarthshubham.payer.service.PriorAuthDecisionMetrics.Outcome;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Claim;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.springframework.stereotype.Service;

@Service
public class PriorAuthMetricsService implements MeterBinder {

  private static final List<Integer> PERIOD_DAYS = List.of(7, 30, 90);
  private static final Duration SNAPSHOT_TTL = Duration.ofSeconds(10);

  private final IGenericClient fhirClient;
  private final SlaClock slaClock;
  private final PriorAuthDecisionMetrics decisions;
  private Snapshot snapshot;

  PriorAuthMetricsService(
      IGenericClient fhirClient, SlaClock slaClock, PriorAuthDecisionMetrics decisions) {
    this.fhirClient = fhirClient;
    this.slaClock = slaClock;
    this.decisions = decisions;
  }

  public PriorAuthMetricsResponse report(String period) {
    Snapshot current = snapshot();
    if (current.failure() != null) {
      throw current.failure();
    }
    return current.reports().get(period);
  }

  @Override
  public void bindTo(MeterRegistry registry) {
    Gauge.builder("payer.prior.auth.overdue", this, service -> service.overdue())
        .description("Pending prior authorizations past the decision deadline")
        .register(registry);
    for (int days : PERIOD_DAYS) {
      String period = period(days);
      registerCount(registry, period, APPROVED, report -> report.approved().count());
      registerCount(registry, period, DENIED, report -> report.denied().count());
      registerCount(registry, period, PENDED, report -> report.pended().count());
      Gauge.builder(
              "payer.prior.auth.median.decision",
              this,
              service ->
                  service.metric(
                      period,
                      report ->
                          report.medianDecisionSeconds() == null
                              ? Double.NaN
                              : report.medianDecisionSeconds()))
          .baseUnit("seconds")
          .description("Median time to a final prior authorization decision")
          .tag("period", period)
          .register(registry);
    }
  }

  private void registerCount(
      MeterRegistry registry,
      String period,
      Outcome outcome,
      ToDoubleFunction<PriorAuthMetricsResponse> count) {
    Gauge.builder("payer.prior.auth.requests", this, service -> service.metric(period, count))
        .description("Current prior authorization request count by outcome and submission period")
        .tag("period", period)
        .tag("outcome", outcome.label)
        .register(registry);
  }

  private double metric(String period, ToDoubleFunction<PriorAuthMetricsResponse> measure) {
    Snapshot current = snapshot();
    return current.failure() == null
        ? measure.applyAsDouble(current.reports().get(period))
        : Double.NaN;
  }

  private double overdue() {
    Snapshot current = snapshot();
    return current.failure() == null ? current.overdue() : Double.NaN;
  }

  private synchronized Snapshot snapshot() {
    Instant now = slaClock.now();
    if (snapshot != null && now.isBefore(snapshot.expiresAt())) {
      return snapshot;
    }
    try {
      List<RequestOutcome> requests = requestOutcomes(now);
      Map<String, PriorAuthMetricsResponse> reports = new HashMap<>();
      for (int days : PERIOD_DAYS) {
        reports.put(period(days), summarize(days, requests, now));
      }
      long overdue = requests.stream().filter(RequestOutcome::overdue).count();
      snapshot =
          new Snapshot(slaClock.now().plus(SNAPSHOT_TTL), Map.copyOf(reports), overdue, null);
    } catch (BaseServerResponseException ex) {
      snapshot = new Snapshot(slaClock.now().plus(SNAPSHOT_TTL), Map.of(), 0, ex);
    }
    return snapshot;
  }

  private List<RequestOutcome> requestOutcomes(Instant now) {
    Bundle page =
        fhirClient
            .search()
            .forResource(Claim.class)
            .where(Claim.USE.exactly().code(Claim.Use.PREAUTHORIZATION.toCode()))
            .and(Claim.STATUS.exactly().code(Claim.ClaimStatus.ACTIVE.toCode()))
            .revInclude(ClaimResponse.INCLUDE_REQUEST)
            .count(100)
            .returnBundle(Bundle.class)
            .execute();
    List<RequestOutcome> requests = new ArrayList<>();
    while (true) {
      collectOutcomes(page, now, requests);
      if (page.getLink(Bundle.LINK_NEXT) == null) {
        return requests;
      }
      page = fhirClient.loadPage().next(page).execute();
    }
  }

  private void collectOutcomes(Bundle page, Instant now, List<RequestOutcome> requests) {
    Map<String, List<ClaimResponse>> responses =
        PageMapper.resources(page, ClaimResponse.class).stream()
            .filter(response -> response.getUse() == ClaimResponse.Use.PREAUTHORIZATION)
            .filter(ClaimResponse::hasRequest)
            .filter(ClaimResponse::hasCreated)
            .filter(response -> !response.getCreated().toInstant().isAfter(now))
            .filter(response -> !response.getRequest().getReferenceElement().isAbsolute())
            .collect(
                Collectors.groupingBy(
                    response ->
                        response.getRequest().getReferenceElement().toVersionless().getValue()));
    for (Claim claim : PageMapper.resources(page, Claim.class)) {
      if (!claim.hasCreated() || claim.getCreated().toInstant().isAfter(now)) {
        continue;
      }
      Instant submitted = claim.getCreated().toInstant();
      responses.getOrDefault(ClaimSubmitService.referenceOf(claim), List.of()).stream()
          .filter(response -> sameReference(response.getPatient(), claim.getPatient()))
          .max(ClaimInquiryService.CURRENT_DECISION_ORDER)
          .filter(response -> response.getStatus() == ClaimResponse.ClaimResponseStatus.ACTIVE)
          .ifPresent(
              response ->
                  decisions
                      .outcome(response)
                      .ifPresent(
                          outcome -> {
                            boolean overdue =
                                outcome == PENDED
                                    && now.isAfter(
                                        slaClock.deadlineFor(
                                            claim, PasRequest.expedited(claim), now));
                            requests.add(
                                new RequestOutcome(
                                    submitted,
                                    response.getCreated().toInstant(),
                                    outcome,
                                    overdue));
                          }));
    }
  }

  private static PriorAuthMetricsResponse summarize(
      int days, List<RequestOutcome> requests, Instant now) {
    Instant start = now.minus(days, ChronoUnit.DAYS);
    Map<Outcome, Long> counts = new EnumMap<>(Outcome.class);
    List<Long> decisionMillis = new ArrayList<>();
    long total = 0;
    for (RequestOutcome request : requests) {
      if (request.submitted().isBefore(start)) {
        continue;
      }
      counts.merge(request.outcome(), 1L, Long::sum);
      total++;
      if (request.outcome() != PENDED && !request.decided().isBefore(request.submitted())) {
        decisionMillis.add(Duration.between(request.submitted(), request.decided()).toMillis());
      }
    }
    return new PriorAuthMetricsResponse(
        period(days),
        total,
        percentage(counts.getOrDefault(APPROVED, 0L), total),
        percentage(counts.getOrDefault(DENIED, 0L), total),
        percentage(counts.getOrDefault(PENDED, 0L), total),
        medianSeconds(decisionMillis));
  }

  private static PriorAuthMetricsResponse.Outcome percentage(long count, long total) {
    return new PriorAuthMetricsResponse.Outcome(count, total == 0 ? 0 : count * 100.0 / total);
  }

  private static Double medianSeconds(List<Long> times) {
    if (times.isEmpty()) {
      return null;
    }
    times.sort(Long::compare);
    int middle = times.size() / 2;
    return times.size() % 2 == 0
        ? (times.get(middle - 1) / 1000.0 + times.get(middle) / 1000.0) / 2
        : times.get(middle) / 1000.0;
  }

  private static String period(int days) {
    return days + "d";
  }

  private record RequestOutcome(
      Instant submitted, Instant decided, Outcome outcome, boolean overdue) {}

  private record Snapshot(
      Instant expiresAt,
      Map<String, PriorAuthMetricsResponse> reports,
      long overdue,
      BaseServerResponseException failure) {}
}
