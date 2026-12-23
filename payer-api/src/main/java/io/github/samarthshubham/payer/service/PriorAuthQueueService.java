package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.service.ClaimSubmitService.sameReference;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import io.github.samarthshubham.payer.dto.PageResponse;
import io.github.samarthshubham.payer.dto.PriorAuthQueueItem;
import io.github.samarthshubham.payer.mapper.PageMapper;
import io.github.samarthshubham.payer.mapper.PriorAuthQueueMapper;
import io.github.samarthshubham.payer.mapper.ReviewActions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Claim;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.ClaimResponse.AdjudicationComponent;
import org.hl7.fhir.r4.model.Patient;
import org.springframework.stereotype.Service;

@Service
public class PriorAuthQueueService {

  private static final int PAGE_SIZE = 100;

  private final IGenericClient fhirClient;
  private final SlaClock slaClock;
  private final PriorAuthQueueMapper mapper;

  public PriorAuthQueueService(
      IGenericClient fhirClient, SlaClock slaClock, PriorAuthQueueMapper mapper) {
    this.fhirClient = fhirClient;
    this.slaClock = slaClock;
    this.mapper = mapper;
  }

  public PageResponse<PriorAuthQueueItem> pended() {
    Instant now = slaClock.now();
    List<PriorAuthQueueItem> items =
        currentDecisions().stream()
            .filter(current -> isPended(current.response()))
            .filter(current -> !CdexRequestService.requested(current.claim()))
            .map(current -> toItem(current, now))
            .toList();
    return new PageResponse<>(items, items.size());
  }

  public PageResponse<PriorAuthQueueItem> decided() {
    Instant now = slaClock.now();
    List<PriorAuthQueueItem> items =
        currentDecisions().stream()
            .filter(current -> isFinal(ReviewActions.decision(current.response())))
            .map(current -> toItem(current, now))
            .sorted(
                Comparator.comparing(PriorAuthQueueItem::decidedAt)
                    .reversed()
                    .thenComparing(PriorAuthQueueItem::claimId))
            .toList();
    return new PageResponse<>(
        List.copyOf(items.subList(0, Math.min(items.size(), PAGE_SIZE))), items.size());
  }

  private static boolean isFinal(String decision) {
    return ReviewActions.APPROVED.equals(decision) || ReviewActions.DENIED.equals(decision);
  }

  private List<CurrentDecision> currentDecisions() {
    Bundle page =
        fhirClient
            .search()
            .forResource(Claim.class)
            .where(Claim.USE.exactly().code(Claim.Use.PREAUTHORIZATION.toCode()))
            .and(Claim.STATUS.exactly().code(Claim.ClaimStatus.ACTIVE.toCode()))
            .include(Claim.INCLUDE_PATIENT)
            .revInclude(ClaimResponse.INCLUDE_REQUEST)
            .count(PAGE_SIZE)
            .returnBundle(Bundle.class)
            .execute();
    List<CurrentDecision> decisions = new ArrayList<>();
    while (true) {
      decisions.addAll(decisionsOnPage(page));
      if (page.getLink(Bundle.LINK_NEXT) == null) {
        return decisions;
      }
      page = fhirClient.loadPage().next(page).execute();
    }
  }

  private List<CurrentDecision> decisionsOnPage(Bundle page) {
    Map<String, Patient> patients =
        PageMapper.resources(page, Patient.class).stream()
            .collect(
                Collectors.toMap(Patient::getIdPart, Function.identity(), (first, next) -> first));
    Map<String, List<ClaimResponse>> responses =
        PageMapper.resources(page, ClaimResponse.class).stream()
            .filter(response -> response.getUse() == ClaimResponse.Use.PREAUTHORIZATION)
            .filter(ClaimResponse::hasRequest)
            .filter(ClaimResponse::hasCreated)
            .filter(response -> !response.getRequest().getReferenceElement().isAbsolute())
            .collect(
                Collectors.groupingBy(
                    response ->
                        response.getRequest().getReferenceElement().toVersionless().getValue()));

    List<CurrentDecision> decisions = new ArrayList<>();
    for (Claim claim : PageMapper.resources(page, Claim.class)) {
      if (!claim.hasPatient() || claim.getPatient().getReferenceElement().isAbsolute()) {
        continue;
      }
      Patient patient = patients.get(claim.getPatient().getReferenceElement().getIdPart());
      if (patient == null) {
        continue;
      }
      responses.getOrDefault(ClaimSubmitService.referenceOf(claim), List.of()).stream()
          .filter(response -> sameReference(response.getPatient(), claim.getPatient()))
          .max(ClaimInquiryService.CURRENT_DECISION_ORDER)
          .ifPresent(response -> decisions.add(new CurrentDecision(claim, response, patient)));
    }
    return decisions;
  }

  private PriorAuthQueueItem toItem(CurrentDecision current, Instant now) {
    Claim claim = current.claim();
    ClaimResponse response = current.response();
    boolean expedited = PasRequest.expedited(claim);
    Instant deadline = slaClock.deadlineFor(claim, expedited, now);
    String decision = ReviewActions.decision(response);
    Instant decidedAt = isFinal(decision) ? response.getCreated().toInstant() : null;
    return mapper.toItem(
        claim,
        response,
        current.patient(),
        expedited,
        deadline,
        slaClock.remaining(deadline, decidedAt == null ? now : decidedAt),
        decidedAt == null ? null : decision,
        decidedAt);
  }

  static boolean isPended(ClaimResponse response) {
    return ReviewActions.PENDED.equals(ReviewActions.decision(response));
  }

  static boolean hasPendingAction(AdjudicationComponent adjudication) {
    return ReviewActions.codes(adjudication).anyMatch("A4"::equals);
  }

  private record CurrentDecision(Claim claim, ClaimResponse response, Patient patient) {}
}
