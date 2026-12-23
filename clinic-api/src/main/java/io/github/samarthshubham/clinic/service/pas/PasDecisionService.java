package io.github.samarthshubham.clinic.service.pas;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.TokenClientParam;
import io.github.samarthshubham.clinic.client.PasInquiryClient;
import io.github.samarthshubham.clinic.client.PayerApiException;
import io.github.samarthshubham.clinic.dto.ClinicianAlert;
import io.github.samarthshubham.clinic.dto.PriorAuthResponse;
import io.github.samarthshubham.clinic.dto.PriorAuthResponse.Status;
import io.github.samarthshubham.clinic.exception.PasSubmissionUnavailableException;
import io.github.samarthshubham.clinic.mapper.FlagMapper;
import io.github.samarthshubham.clinic.service.FhirPages;
import io.github.samarthshubham.clinic.service.Notifier;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Flag;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Organization;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.PrimitiveType;
import org.hl7.fhir.r4.model.Task;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class PasDecisionService {

  public static final String SECRET_HEADER = "X-PAS-Decision-Secret";
  static final String RECORD_SYSTEM = "http://praxis.clinic/fhir/identifier/pas-decision";
  private static final String NOTIFIED_TAG = "inbox-notified";
  private static final String OVERDUE_TAG = "deadline-alerted";
  private static final String PRIORITY_SYSTEM =
      "http://terminology.hl7.org/CodeSystem/processpriority";
  private static final Duration EXPEDITED_DECISION = Duration.ofHours(72);
  private static final Duration STANDARD_DECISION = Duration.ofDays(7);
  private static final String REVIEW_ACTION = PasInquiryRequest.PAS + "extension-reviewAction";
  private static final String REVIEW_CODE = PasInquiryRequest.PAS + "extension-reviewActionCode";
  private static final String X12_ACTION_SYSTEM = "https://codesystem.x12.org/005010/306";

  private final IGenericClient fhirClient;
  private final PasInquiryClient inquiryClient;
  private final List<Notifier> notifiers;
  private final String webhookSecret;
  private final TaskExecutor executor;
  private final Duration pollInterval;
  private final Duration maxPollInterval;
  private final Clock clock;
  private final AtomicBoolean refreshQueued = new AtomicBoolean();
  private final Map<String, PollSchedule> pollSchedules = new HashMap<>();

  @Autowired
  public PasDecisionService(
      IGenericClient fhirClient,
      PasInquiryClient inquiryClient,
      List<Notifier> notifiers,
      @Value("${clinic.payer.decision-webhook-secret}") String webhookSecret,
      @Qualifier("applicationTaskExecutor") TaskExecutor executor,
      @Value("${clinic.payer.decision-poll-interval}") Duration pollInterval,
      @Value("${clinic.payer.decision-poll-max-interval}") Duration maxPollInterval) {
    this(
        fhirClient,
        inquiryClient,
        notifiers,
        webhookSecret,
        executor,
        pollInterval,
        maxPollInterval,
        Clock.systemUTC());
  }

  PasDecisionService(
      IGenericClient fhirClient,
      PasInquiryClient inquiryClient,
      List<Notifier> notifiers,
      String webhookSecret,
      TaskExecutor executor,
      Duration pollInterval,
      Duration maxPollInterval,
      Clock clock) {
    this.fhirClient = fhirClient;
    this.inquiryClient = inquiryClient;
    this.notifiers = List.copyOf(notifiers);
    this.webhookSecret = webhookSecret;
    this.executor = executor;
    this.pollInterval = pollInterval;
    this.maxPollInterval = maxPollInterval;
    this.clock = clock;
  }

  public boolean isTrustedWebhookSecret(String presentedSecret) {
    return !webhookSecret.isBlank()
        && presentedSecret != null
        && MessageDigest.isEqual(
            webhookSecret.getBytes(StandardCharsets.UTF_8),
            presentedSecret.getBytes(StandardCharsets.UTF_8));
  }

  public PriorAuthResponse track(Bundle submission, ClaimResponse initialDecision) {
    Bundle request = PasInquiryRequest.fromSubmission(submission);
    var claim = PasInquiryRequest.claim(request);
    if (!matchesParties(request, initialDecision)) {
      throw new PasSubmissionUnavailableException(
          "The payer response did not match the submitted prior authorization.");
    }
    String originalId = claim.getRelatedFirstRep().getReference().getValue();
    String key = recordKey(originalId);
    Bundle record =
        new Bundle()
            .setType(Bundle.BundleType.COLLECTION)
            .setIdentifier(new Identifier().setSystem(RECORD_SYSTEM).setValue(key));
    var submittedClaim = (org.hl7.fhir.r4.model.Claim) submission.getEntryFirstRep().getResource();
    if (submittedClaim.hasCreated()) {
      record.setTimestamp(submittedClaim.getCreated());
    }
    record.addEntry().setFullUrl("urn:uuid:" + UUID.randomUUID()).setResource(request);
    record
        .addEntry()
        .setFullUrl("urn:uuid:" + UUID.randomUUID())
        .setResource(initialDecision.copy());
    var created =
        fhirClient
            .create()
            .resource(record)
            .conditionalByUrl("Bundle?identifier=" + RECORD_SYSTEM + "|" + key)
            .execute();
    if (Boolean.FALSE.equals(created.getCreated())) {
      Bundle existing =
          fhirClient.read().resource(Bundle.class).withId(created.getId().getIdPart()).execute();
      return tracked(existing)
          .map(AuthorizationRecord::response)
          .orElseThrow(
              () ->
                  new PasSubmissionUnavailableException(
                      "The prior authorization could not be read. Try again."));
    }
    return new AuthorizationRecord(request, initialDecision, submittedAt(record, request))
        .response();
  }

  Optional<PriorAuthResponse> findByOrder(String orderId) {
    return findByClaim(PasBundleBuilder.CLAIM_ID_PREFIX + orderId)
        .map(this::withDocuments)
        .filter(result -> orderId.equals(result.orderId()));
  }

  Optional<String> documentRequestPatient(
      String claimId, String requestId, String memberId, String providerNpi) {
    return findByClaim(claimId)
        .filter(entry -> entry.response().status() == Status.PENDED)
        .filter(
            entry ->
                entry.decision().hasPreAuthRef()
                    && requestId.equals(entry.decision().getPreAuthRef() + "-documents"))
        .filter(
            entry ->
                entry.inquiry().getEntry().stream()
                    .map(Bundle.BundleEntryComponent::getResource)
                    .filter(Patient.class::isInstance)
                    .map(Patient.class::cast)
                    .flatMap(patient -> patient.getIdentifier().stream())
                    .anyMatch(
                        id ->
                            CdexTaskService.MEMBER_SYSTEM.equals(id.getSystem())
                                && memberId.equals(id.getValue())))
        .filter(
            entry -> {
              var provider = PasInquiryRequest.claim(entry.inquiry()).getProvider();
              return entry.inquiry().getEntry().stream()
                  .filter(
                      part ->
                          PasInquiryRequest.matches(
                              new org.hl7.fhir.r4.model.Reference(part.getFullUrl()), provider))
                  .map(Bundle.BundleEntryComponent::getResource)
                  .filter(Organization.class::isInstance)
                  .map(Organization.class::cast)
                  .flatMap(org -> org.getIdentifier().stream())
                  .anyMatch(
                      id ->
                          CdexTaskService.NPI_SYSTEM.equals(id.getSystem())
                              && providerNpi.equals(id.getValue()));
            })
        .map(AuthorizationRecord::patientReference);
  }

  private Optional<AuthorizationRecord> findByClaim(String claimId) {
    Bundle found =
        search(
            new TokenClientParam("identifier")
                .exactly()
                .systemAndCode(RECORD_SYSTEM, recordKey(claimId)));
    return found.getEntry().stream()
        .map(Bundle.BundleEntryComponent::getResource)
        .filter(Bundle.class::isInstance)
        .map(Bundle.class::cast)
        .flatMap(bundle -> tracked(bundle).stream())
        .filter(
            entry ->
                claimId.equals(
                    PasInquiryRequest.claim(entry.inquiry())
                        .getRelatedFirstRep()
                        .getReference()
                        .getValue()))
        .findFirst();
  }

  private PriorAuthResponse withDocuments(AuthorizationRecord entry) {
    var response = entry.response();
    if (response.status() == Status.PENDED && entry.decision().hasPreAuthRef()) {
      String key = entry.decision().getPreAuthRef() + "-documents";
      Bundle tasks =
          fhirClient
              .search()
              .forResource(Task.class)
              .where(Task.IDENTIFIER.exactly().systemAndCode(CdexTaskService.REQUEST_SYSTEM, key))
              .and(Task.STATUS.exactly().code("requested"))
              .returnBundle(Bundle.class)
              .execute();
      if (tasks != null && tasks.hasEntry()) {
        return documentsRequested(response);
      }
    }
    return response;
  }

  public record OrderAuthorization(
      String patientId,
      PriorAuthResponse response,
      LocalDate documentsRequestedOn,
      String documentRequestAlertId) {}

  public Map<String, OrderAuthorization> authorizationsByOrder() {
    Set<String> requested = requestedDocumentKeys();
    Map<String, Flag> requestAlerts = documentRequestAlerts();
    Map<String, OrderAuthorization> results = new HashMap<>();
    for (Bundle page = allRecords(); ; page = fhirClient.loadPage().next(page).execute()) {
      for (var entry : page.getEntry()) {
        if (entry.getResource() instanceof Bundle bundle) {
          tracked(bundle)
              .ifPresent(
                  record -> {
                    var authorization = authorization(record, requested, requestAlerts);
                    results.put(authorization.response().orderId(), authorization);
                  });
        }
      }
      if (page.getLink(Bundle.LINK_NEXT) == null) {
        return results;
      }
    }
  }

  private static OrderAuthorization authorization(
      AuthorizationRecord record, Set<String> requested, Map<String, Flag> requestAlerts) {
    var response = record.response();
    String patientId = new IdType(record.patientReference()).getIdPart();
    String key = record.decision().getPreAuthRef() + "-documents";
    if (response.status() != Status.PENDED
        || !record.decision().hasPreAuthRef()
        || !requested.contains(key)) {
      return new OrderAuthorization(patientId, response, null, null);
    }
    Flag alert = requestAlerts.get(recordKey(key));
    LocalDate requestedOn =
        alert == null || !alert.getPeriod().hasStart()
            ? null
            : LocalDate.ofInstant(alert.getPeriod().getStart().toInstant(), ZoneId.systemDefault());
    return new OrderAuthorization(
        patientId,
        documentsRequested(response),
        requestedOn,
        alert == null ? null : alert.getIdElement().getIdPart());
  }

  private Set<String> requestedDocumentKeys() {
    Bundle first =
        fhirClient
            .search()
            .forResource(Task.class)
            .where(Task.IDENTIFIER.hasSystemWithAnyCode(CdexTaskService.REQUEST_SYSTEM))
            .and(Task.STATUS.exactly().code("requested"))
            .returnBundle(Bundle.class)
            .execute();
    return FhirPages.resources(fhirClient, first, Task.class).stream()
        .flatMap(task -> task.getIdentifier().stream())
        .filter(id -> CdexTaskService.REQUEST_SYSTEM.equals(id.getSystem()))
        .map(Identifier::getValue)
        .collect(Collectors.toSet());
  }

  private Map<String, Flag> documentRequestAlerts() {
    Bundle first =
        fhirClient
            .search()
            .forResource(Flag.class)
            .where(
                new TokenClientParam("identifier")
                    .hasSystemWithAnyCode(FlagMapper.DOCUMENT_REQUEST_ALERT_IDENTIFIER_SYSTEM))
            .returnBundle(Bundle.class)
            .execute();
    return FhirPages.resources(fhirClient, first, Flag.class).stream()
        .collect(
            Collectors.toMap(
                flag -> flag.getIdentifierFirstRep().getValue(), Function.identity(), (a, b) -> a));
  }

  private static PriorAuthResponse documentsRequested(PriorAuthResponse response) {
    return new PriorAuthResponse(
        response.orderId(),
        Status.DOCUMENTS_REQUESTED,
        null,
        null,
        null,
        response.decisionDueAt(),
        response.payerName());
  }

  List<PriorAuthResponse> listByPatient(String patientId) {
    List<PriorAuthResponse> results = new ArrayList<>();
    for (Bundle page = allRecords(); ; page = fhirClient.loadPage().next(page).execute()) {
      for (var entry : page.getEntry()) {
        if (entry.getResource() instanceof Bundle bundle) {
          tracked(bundle)
              .filter(record -> ("Patient/" + patientId).equals(record.patientReference()))
              .map(this::withDocuments)
              .ifPresent(results::add);
        }
      }
      if (page.getLink(Bundle.LINK_NEXT) == null) {
        return List.copyOf(results);
      }
    }
  }

  private static String recordKey(String claimIdentifier) {
    return UUID.nameUUIDFromBytes(claimIdentifier.getBytes(StandardCharsets.UTF_8)).toString();
  }

  private Bundle allRecords() {
    return search(new TokenClientParam("identifier").hasSystemWithAnyCode(RECORD_SYSTEM));
  }

  private Bundle search(ca.uhn.fhir.rest.gclient.ICriterion<TokenClientParam> criterion) {
    return fhirClient
        .search()
        .forResource(Bundle.class)
        .where(criterion)
        .returnBundle(Bundle.class)
        .execute();
  }

  public void requestRefresh() {
    if (refreshQueued.compareAndSet(false, true)) {
      executor.execute(this::refreshQueuedNotifications);
    }
  }

  private synchronized void refreshQueuedNotifications() {
    refreshQueued.set(false);
    try {
      refreshPending();
    } catch (RuntimeException e) {
      log.warn("Clinic PAS decision refresh failed: {}", e.getClass().getSimpleName());
    }
  }

  @Scheduled(
      fixedDelayString = "${clinic.payer.decision-poll-interval}",
      initialDelayString = "${clinic.payer.decision-poll-interval}")
  public synchronized void pollDue() {
    forEachRecord(
        (bundle, record) -> {
          if (dueForPoll(bundle.getIdElement().getIdPart(), record)) {
            refresh(bundle, record);
          }
        });
  }

  synchronized void refreshPending() {
    forEachRecord(this::refresh);
  }

  private void forEachRecord(BiConsumer<Bundle, AuthorizationRecord> action) {
    for (Bundle page = allRecords(); ; page = fhirClient.loadPage().next(page).execute()) {
      for (Bundle.BundleEntryComponent entry : page.getEntry()) {
        if (entry.getResource() instanceof Bundle bundle) {
          try {
            tracked(bundle).ifPresent(record -> action.accept(bundle, record));
          } catch (RuntimeException e) {
            log.warn("Clinic PAS decision refresh failed: {}", e.getClass().getSimpleName());
          }
        }
      }
      if (page.getLink(Bundle.LINK_NEXT) == null) {
        return;
      }
    }
  }

  private boolean dueForPoll(String recordId, AuthorizationRecord record) {
    if (!undecided(record)) {
      pollSchedules.remove(recordId);
      return true;
    }
    Instant now = clock.instant();
    PollSchedule last = pollSchedules.get(recordId);
    if (last != null && now.isBefore(last.nextCheck())) {
      return false;
    }
    Duration doubled = last == null ? pollInterval : last.delay().multipliedBy(2);
    Duration delay = doubled.compareTo(maxPollInterval) < 0 ? doubled : maxPollInterval;
    pollSchedules.put(
        recordId,
        new PollSchedule(delay, keepingDueTimeChecks(now, delay, record.decisionDueAt())));
    return true;
  }

  private Instant keepingDueTimeChecks(Instant now, Duration delay, Instant dueAt) {
    Instant next = now.plus(delay);
    Instant lastPollBeforeDue = dueAt.minus(pollInterval.multipliedBy(2));
    if (now.isBefore(lastPollBeforeDue) && next.isAfter(lastPollBeforeDue)) {
      return lastPollBeforeDue;
    }
    Instant justAfterDue = dueAt.plusSeconds(1);
    return now.isBefore(dueAt) && next.isAfter(justAfterDue) ? justAfterDue : next;
  }

  private static boolean undecided(AuthorizationRecord record) {
    Status status = record.response().status();
    return status == Status.SUBMITTED || status == Status.PENDED;
  }

  private void refresh(Bundle bundle, AuthorizationRecord record) {
    Status status = record.response().status();
    if (!undecided(record)) {
      if (status != Status.NOT_REQUIRED
          && bundle.getMeta().getTag(RECORD_SYSTEM, NOTIFIED_TAG) == null) {
        recordFinal(bundle, record);
      }
      return;
    }
    if (!applyLatestDecision(bundle, record)) {
      alertWhenOverdue(bundle, record);
    }
  }

  private boolean applyLatestDecision(Bundle bundle, AuthorizationRecord record) {
    Bundle query = PasInquiryRequest.forInquiry(record.inquiry(), clock.instant());
    ClaimResponse current = record.decision();
    Optional<ClaimResponse> reply;
    try {
      reply = inquiryClient.inquire(query);
    } catch (PayerApiException e) {
      log.warn("Clinic PAS inquiry failed: {}", e.getClass().getSimpleName());
      return false;
    }
    var decision =
        reply
            .filter(
                candidate ->
                    matchesParties(query, candidate)
                        && (!current.hasPreAuthRef()
                            || Objects.equals(current.getPreAuthRef(), candidate.getPreAuthRef()))
                        && candidate.getOutcome() == ClaimResponse.RemittanceOutcome.COMPLETE
                        && !current.getCreated().after(candidate.getCreated()))
            .orElse(null);
    if (decision == null) {
      return false;
    }
    AuthorizationRecord latest =
        new AuthorizationRecord(record.inquiry(), decision, record.submittedAt());
    Status finalStatus = latest.response().status();
    if (finalStatus == Status.NOT_REQUIRED) {
      bundle.getEntry().get(1).setResource(decision);
      fhirClient.update().resource(bundle).execute();
      return true;
    }
    if (finalStatus != Status.SUBMITTED && finalStatus != Status.PENDED) {
      recordFinal(bundle, latest);
      return true;
    }
    return false;
  }

  private void alertWhenOverdue(Bundle bundle, AuthorizationRecord record) {
    if (bundle.getMeta().getTag(RECORD_SYSTEM, OVERDUE_TAG) != null
        || !clock.instant().isAfter(record.decisionDueAt())) {
      return;
    }
    var alert =
        new ClinicianAlert(
            record.patientReference(),
            "Bundle/" + bundle.getIdPart(),
            "Prior authorization decision overdue",
            ClinicianAlert.Kind.PRIOR_AUTH_DECISION_OVERDUE);
    notifiers.forEach(notifier -> notifier.send(alert));
    bundle.getMeta().addTag(RECORD_SYSTEM, OVERDUE_TAG, null);
    fhirClient.update().resource(bundle).execute();
  }

  private void recordFinal(Bundle bundle, AuthorizationRecord record) {
    var response = record.response();
    String outcome =
        switch (response.status()) {
          case APPROVED -> "approved";
          case DENIED -> "denied";
          default -> "decision updated";
        };
    String reason = "Prior authorization " + outcome;
    if (response.status() == Status.APPROVED && response.authorizationNumber() != null) {
      reason += ", auth #" + response.authorizationNumber();
    }
    var alert =
        new ClinicianAlert(
            record.patientReference(),
            "Bundle/" + bundle.getIdPart(),
            reason,
            ClinicianAlert.Kind.PRIOR_AUTH_DECISION);
    // Conditional Flag creation also deduplicates a retry after acknowledgment.
    notifiers.forEach(notifier -> notifier.send(alert));
    bundle.getEntry().get(1).setResource(record.decision());
    bundle.getMeta().addTag(RECORD_SYSTEM, NOTIFIED_TAG, null);
    fhirClient.update().resource(bundle).execute();
  }

  private static Optional<AuthorizationRecord> tracked(Bundle bundle) {
    if (bundle.getEntry().size() != 2
        || !RECORD_SYSTEM.equals(bundle.getIdentifier().getSystem())
        || !(bundle.getEntryFirstRep().getResource() instanceof Bundle inquiry)
        || !inquiry.hasEntry()
        || !(inquiry.getEntryFirstRep().getResource() instanceof org.hl7.fhir.r4.model.Claim claim)
        || !claim.getRelatedFirstRep().getReference().hasValue()
        || !claim
            .getRelatedFirstRep()
            .getReference()
            .getValue()
            .startsWith(PasBundleBuilder.CLAIM_ID_PREFIX)
        || !(bundle.getEntry().get(1).getResource() instanceof ClaimResponse decision)
        || !matchesParties(inquiry, decision)) {
      return Optional.empty();
    }
    return Optional.of(new AuthorizationRecord(inquiry, decision, submittedAt(bundle, inquiry)));
  }

  private static Instant submittedAt(Bundle record, Bundle inquiry) {
    if (record.hasTimestamp()) {
      return record.getTimestamp().toInstant();
    }
    return PasInquiryRequest.claim(inquiry).getCreated().toInstant();
  }

  private record PollSchedule(Duration delay, Instant nextCheck) {}

  private record AuthorizationRecord(Bundle inquiry, ClaimResponse decision, Instant submittedAt) {

    Instant decisionDueAt() {
      boolean expedited =
          PasInquiryRequest.claim(inquiry).getPriority().getCoding().stream()
              .anyMatch(
                  coding ->
                      PRIORITY_SYSTEM.equals(coding.getSystem())
                          && "stat".equals(coding.getCode()));
      return submittedAt.plus(expedited ? EXPEDITED_DECISION : STANDARD_DECISION);
    }

    String patientReference() {
      return PasInquiryRequest.claim(inquiry)
          .getPatient()
          .getReferenceElement()
          .toUnqualifiedVersionless()
          .getValue();
    }

    PriorAuthResponse response() {
      String claimId =
          PasInquiryRequest.claim(inquiry).getRelatedFirstRep().getReference().getValue();
      String orderId = claimId.substring(PasBundleBuilder.CLAIM_ID_PREFIX.length());
      List<ClaimResponse.AdjudicationComponent> items =
          decision.getItem().stream().flatMap(item -> item.getAdjudication().stream()).toList();
      List<String> codes =
          items.stream().map(PasDecisionService::reviewCode).filter(Objects::nonNull).toList();
      Status status = status(codes);
      String auth =
          items.stream()
              .filter(item -> "A1".equals(reviewCode(item)))
              .map(PasDecisionService::authorizationNumber)
              .filter(Objects::nonNull)
              .findFirst()
              .orElse(codes.contains("A1") ? decision.getPreAuthRef() : null);
      CodeableConcept reason =
          items.stream()
              .filter(item -> "A3".equals(reviewCode(item)))
              .filter(ClaimResponse.AdjudicationComponent::hasReason)
              .map(ClaimResponse.AdjudicationComponent::getReason)
              .findFirst()
              .orElse(null);
      String reasonCode = reason == null ? null : reason.getCodingFirstRep().getCode();
      String reasonText = reason == null ? null : reason.getText();
      var dueAt =
          status == Status.SUBMITTED || status == Status.PENDED
              ? decisionDueAt().atOffset(ZoneOffset.UTC)
              : null;
      return new PriorAuthResponse(
          orderId, status, auth, reasonCode, reasonText, dueAt, payerName());
    }

    private String payerName() {
      var insurer = PasInquiryRequest.claim(inquiry).getInsurer();
      return inquiry.getEntry().stream()
          .filter(
              part ->
                  PasInquiryRequest.matches(
                      new org.hl7.fhir.r4.model.Reference(part.getFullUrl()), insurer))
          .map(Bundle.BundleEntryComponent::getResource)
          .filter(Organization.class::isInstance)
          .map(Organization.class::cast)
          .map(Organization::getName)
          .filter(Objects::nonNull)
          .findFirst()
          .orElse(null);
    }

    private Status status(List<String> codes) {
      if (codes.contains("A4")) {
        return Status.PENDED;
      }
      if (decision.getOutcome() != ClaimResponse.RemittanceOutcome.COMPLETE
          || codes.isEmpty()
          || !List.of("A1", "A3", "NA").containsAll(codes)) {
        return Status.SUBMITTED;
      }
      if (codes.stream().distinct().count() > 1) {
        return Status.MIXED;
      }
      return switch (codes.getFirst()) {
        case "A1" -> Status.APPROVED;
        case "A3" -> Status.DENIED;
        default -> Status.NOT_REQUIRED;
      };
    }
  }

  private static boolean matchesParties(Bundle inquiry, ClaimResponse decision) {
    var claim = PasInquiryRequest.claim(inquiry);
    return decision.getUse() == ClaimResponse.Use.PREAUTHORIZATION
        && decision.hasCreated()
        && PasInquiryRequest.matches(claim.getPatient(), decision.getPatient())
        && PasInquiryRequest.matches(claim.getProvider(), decision.getRequestor())
        && PasInquiryRequest.matches(claim.getInsurer(), decision.getInsurer());
  }

  private static String reviewCode(ClaimResponse.AdjudicationComponent item) {
    var action = item.getExtensionByUrl(REVIEW_ACTION);
    var code = action == null ? null : action.getExtensionByUrl(REVIEW_CODE);
    if (code == null || !(code.getValue() instanceof CodeableConcept concept)) {
      return null;
    }
    return concept.getCoding().stream()
        .filter(coding -> X12_ACTION_SYSTEM.equals(coding.getSystem()))
        .findFirst()
        .map(coding -> coding.getCode())
        .orElse(null);
  }

  private static String authorizationNumber(ClaimResponse.AdjudicationComponent item) {
    var action = item.getExtensionByUrl(REVIEW_ACTION);
    var number = action == null ? null : action.getExtensionByUrl("number");
    return number != null && number.getValue() instanceof PrimitiveType<?> value
        ? value.getValueAsString()
        : null;
  }
}
