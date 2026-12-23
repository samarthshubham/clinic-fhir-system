package io.github.samarthshubham.clinic.service;

import static io.github.samarthshubham.clinic.support.FhirClientStub.bundleOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.samarthshubham.clinic.client.CrdClient;
import io.github.samarthshubham.clinic.dto.OrderWorklistItem;
import io.github.samarthshubham.clinic.dto.OrderWorklistItem.DocumentationStatus;
import io.github.samarthshubham.clinic.dto.OrderWorklistItem.NextStep;
import io.github.samarthshubham.clinic.dto.OrderWorklistItem.PriorAuthStatus;
import io.github.samarthshubham.clinic.dto.OrderWorklistResponse;
import io.github.samarthshubham.clinic.dto.PriorAuthResponse;
import io.github.samarthshubham.clinic.mapper.DocumentationMapper;
import io.github.samarthshubham.clinic.mapper.PatientMapper;
import io.github.samarthshubham.clinic.mapper.ServiceRequestMapper;
import io.github.samarthshubham.clinic.service.pas.PasDecisionService;
import io.github.samarthshubham.clinic.service.pas.PasDecisionService.OrderAuthorization;
import io.github.samarthshubham.clinic.support.FhirClientStub;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.QuestionnaireResponse.QuestionnaireResponseStatus;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class OrderWorklistServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-10T10:00:00Z");
  private static final OffsetDateTime PAST = OffsetDateTime.parse("2026-12-09T09:00:00Z");
  private static final OffsetDateTime FUTURE = OffsetDateTime.parse("2026-12-14T09:00:00Z");

  private final FhirClientStub fhir = new FhirClientStub();
  private final PasDecisionService priorAuths = mock(PasDecisionService.class);
  private final Map<String, OrderAuthorization> authorizations = new HashMap<>();
  private final OrderWorklistService service =
      new OrderWorklistService(
          fhir.client(),
          new ServiceRequestMapper(),
          new PatientMapper(),
          priorAuths,
          Clock.fixed(NOW, ZoneOffset.UTC));

  @BeforeEach
  void setUp() {
    when(priorAuths.authorizationsByOrder()).thenReturn(authorizations);
  }

  @Test
  void searchesActiveAndCompletedOrdersWithTheirPatients() {
    service.worklist("open");

    assertThat(fhir.lastSearchCriteria(ServiceRequest.class))
        .containsExactlyInAnyOrder("status=active,completed", "_count=200");
    assertThat(fhir.lastSearchCriteria(QuestionnaireResponse.class))
        .containsExactlyInAnyOrder("_sort=-_lastUpdated", "_count=200");
  }

  @Test
  void readsEveryPageAndSortsNewestFirst() {
    Bundle first = bundleOf(order("o1", "active", "2026-12-01", null), patient());
    first.addLink().setRelation(Bundle.LINK_NEXT).setUrl("page2");
    fhir.givenSearchResult(ServiceRequest.class, first);
    fhir.givenPage("page2", bundleOf(order("o2", "active", "2026-12-08", null)));

    OrderWorklistResponse worklist = service.worklist("open");

    assertThat(worklist.items())
        .extracting(OrderWorklistItem::orderId, OrderWorklistItem::patientName)
        .containsExactly(tuple("o2", "Ramon Castillo"), tuple("o1", "Ramon Castillo"));
    assertThat(worklist.counts()).isEqualTo(new OrderWorklistResponse.Counts(0, 0, 2, 0));
  }

  @Test
  void keepsAnOrderStoredBeforeCoverageWasChecked() {
    givenOrders(order("o1", "active", null, null));

    assertThat(service.worklist("open").items())
        .singleElement()
        .satisfies(
            item -> {
              assertThat(item.coverage()).isNull();
              assertThat(item.patientName()).isNull();
              assertThat(item.documentation().status()).isEqualTo(DocumentationStatus.NOT_NEEDED);
              assertThat(item.priorAuth().status()).isEqualTo(PriorAuthStatus.NOT_NEEDED);
              assertThat(item.nextStep()).isEqualTo(NextStep.VIEW);
            });
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "-",
      value = {
        "covered,no-auth,-,NOT_NEEDED,NOT_NEEDED,VIEW",
        "covered,auth-needed,-,NOT_NEEDED,NOT_SENT,SUBMIT_PRIOR_AUTH",
        "covered,performpa,no-doc,NOT_NEEDED,NOT_SENT,SUBMIT_PRIOR_AUTH",
        "covered,auth-needed,clinical,NOT_STARTED,NOT_SENT,CONTINUE_DOCUMENTATION",
        "covered,no-auth,clinical,NOT_STARTED,NOT_NEEDED,CONTINUE_DOCUMENTATION",
        "not-covered,auth-needed,-,NOT_NEEDED,NOT_NEEDED,VIEW"
      })
  void derivesDocumentationPriorAuthAndNextStepFromTheCoverageCheck(
      String covered,
      String paNeeded,
      String docNeeded,
      DocumentationStatus documentation,
      PriorAuthStatus priorAuth,
      NextStep next) {
    givenOrders(order("o1", "active", "2026-12-08", coverage(covered, paNeeded, docNeeded)));

    OrderWorklistResponse worklist = service.worklist("open");

    OrderWorklistItem item = worklist.items().getFirst();
    assertThat(item.documentation().status()).isEqualTo(documentation);
    assertThat(item.priorAuth().status()).isEqualTo(priorAuth);
    assertThat(item.nextStep()).isEqualTo(next);
    assertThat(worklist.counts().needsAction()).isEqualTo(next == NextStep.VIEW ? 0 : 1);
  }

  @Test
  void countsTheAnswersOfASavedDocumentationForm() {
    givenOrders(
        order("o1", "active", "2026-12-08", coverage("covered", "auth-needed", "clinical")));
    QuestionnaireResponse saved = response("o1", "p1", QuestionnaireResponseStatus.INPROGRESS);
    saved.addItem().setLinkId("a").addAnswer().setValue(new StringType("x"));
    var group = saved.addItem().setLinkId("group");
    group.addItem().setLinkId("b").addAnswer().setValue(new StringType("y"));
    group.addItem().setLinkId("c");
    givenResponses(saved);

    OrderWorklistItem item = service.worklist("needs-action").items().getFirst();

    assertThat(item.documentation())
        .isEqualTo(new OrderWorklistItem.Documentation(DocumentationStatus.IN_PROGRESS, 2));
    assertThat(item.nextStep()).isEqualTo(NextStep.CONTINUE_DOCUMENTATION);
  }

  @Test
  void treatsACompletedFormAsDoneAndAsksToSubmit() {
    givenOrders(
        order("o1", "active", "2026-12-08", coverage("covered", "auth-needed", "clinical")));
    givenResponses(response("o1", "p1", QuestionnaireResponseStatus.COMPLETED));

    OrderWorklistItem item = service.worklist("needs-action").items().getFirst();

    assertThat(item.documentation().status()).isEqualTo(DocumentationStatus.COMPLETE);
    assertThat(item.nextStep()).isEqualTo(NextStep.SUBMIT_PRIOR_AUTH);
  }

  @Test
  void ignoresFormsOfOtherOrdersAndPatientsAndDiscardedOnes() {
    givenOrders(order("o1", "active", "2026-12-08", coverage("covered", "no-auth", "clinical")));
    givenResponses(
        response("o2", "p1", QuestionnaireResponseStatus.COMPLETED),
        response("o1", "p2", QuestionnaireResponseStatus.COMPLETED),
        response("o1", "p1", QuestionnaireResponseStatus.ENTEREDINERROR));

    assertThat(service.worklist("open").items().getFirst().documentation().status())
        .isEqualTo(DocumentationStatus.NOT_STARTED);
  }

  @ParameterizedTest
  @CsvSource({
    "PENDED,false,0,1,VIEW",
    "SUBMITTED,false,0,1,VIEW",
    "PENDED,true,0,1,VIEW",
    "DOCUMENTS_REQUESTED,false,1,0,ATTACH_DOCUMENTS",
    "DOCUMENTS_REQUESTED,true,1,1,ATTACH_DOCUMENTS",
    "APPROVED,false,0,0,VIEW",
    "DENIED,false,0,0,VIEW"
  })
  void placesTrackedAuthorizationsInTheirViews(
      PriorAuthResponse.Status status,
      boolean overdue,
      int needsAction,
      int awaitingPayer,
      NextStep next) {
    givenOrders(order("o1", "active", "2026-12-08", coverage("covered", "auth-needed", null)));
    boolean undecided =
        status != PriorAuthResponse.Status.APPROVED && status != PriorAuthResponse.Status.DENIED;
    authorize("o1", "p1", status, undecided ? (overdue ? PAST : FUTURE) : null);

    OrderWorklistResponse worklist = service.worklist("open");

    OrderWorklistItem item = worklist.items().getFirst();
    assertThat(item.priorAuth().status()).isEqualTo(PriorAuthStatus.valueOf(status.name()));
    assertThat(item.priorAuth().overdue()).isEqualTo(overdue);
    assertThat(item.nextStep()).isEqualTo(next);
    assertThat(worklist.counts())
        .isEqualTo(new OrderWorklistResponse.Counts(needsAction, awaitingPayer, 1, 0));
  }

  @Test
  void ignoresAnAuthorizationRecordedForAnotherPatient() {
    givenOrders(order("o1", "active", "2026-12-08", coverage("covered", "auth-needed", null)));
    authorize("o1", "p2", PriorAuthResponse.Status.APPROVED, null);

    assertThat(service.worklist("open").items().getFirst().priorAuth().status())
        .isEqualTo(PriorAuthStatus.NOT_SENT);
  }

  @Test
  void returnsEachViewWithCountsForAll() {
    givenOrders(
        order("todo", "active", "2026-12-08", coverage("covered", "auth-needed", null)),
        order("waiting", "active", "2026-12-07", coverage("covered", "auth-needed", null)),
        order("done", "completed", "2026-12-01", coverage("covered", "auth-needed", "clinical")));
    authorize("waiting", "p1", PriorAuthResponse.Status.PENDED, FUTURE);
    var counts = new OrderWorklistResponse.Counts(1, 1, 2, 1);

    assertThat(service.worklist("needs-action").items())
        .extracting(OrderWorklistItem::orderId)
        .containsExactly("todo");
    assertThat(service.worklist("awaiting-payer").items())
        .extracting(OrderWorklistItem::orderId)
        .containsExactly("waiting");
    assertThat(service.worklist("open").items())
        .extracting(OrderWorklistItem::orderId)
        .containsExactly("todo", "waiting");
    OrderWorklistResponse completed = service.worklist("completed");
    assertThat(completed.items())
        .singleElement()
        .satisfies(item -> assertThat(item.nextStep()).isEqualTo(NextStep.VIEW));
    assertThat(completed.counts()).isEqualTo(counts);
  }

  @Test
  void rejectsAnUnknownView() {
    assertThatThrownBy(() -> service.worklist("all")).isInstanceOf(IllegalArgumentException.class);
  }

  private void authorize(
      String orderId, String patientId, PriorAuthResponse.Status status, OffsetDateTime due) {
    authorizations.put(
        orderId,
        new OrderAuthorization(
            patientId,
            new PriorAuthResponse(orderId, status, null, null, null, due, null),
            null,
            null));
  }

  private void givenOrders(Resource... resources) {
    fhir.givenSearchResult(ServiceRequest.class, bundleOf(resources));
  }

  private void givenResponses(QuestionnaireResponse... responses) {
    fhir.givenSearchResult(QuestionnaireResponse.class, bundleOf(responses));
  }

  private static QuestionnaireResponse response(
      String orderId, String patientId, QuestionnaireResponseStatus status) {
    QuestionnaireResponse response = new QuestionnaireResponse();
    response.setSubject(new Reference("Patient/" + patientId));
    response.setStatus(status);
    response.addExtension(
        DocumentationMapper.QR_CONTEXT, new Reference("ServiceRequest/" + orderId));
    return response;
  }

  private static ServiceRequest order(
      String id, String status, String authoredOn, Extension coverage) {
    ServiceRequest order = new ServiceRequest();
    order.setId(id);
    order.setSubject(new Reference("Patient/p1"));
    order.setStatus(ServiceRequest.ServiceRequestStatus.fromCode(status));
    if (authoredOn != null) {
      order.setAuthoredOnElement(new DateTimeType(authoredOn));
    }
    if (coverage != null) {
      order.addExtension(coverage);
    }
    return order;
  }

  private static Extension coverage(String covered, String paNeeded, String docNeeded) {
    Extension coverage = new Extension(CrdClient.COVERAGE_INFORMATION);
    coverage.addExtension("covered", new CodeType(covered));
    coverage.addExtension("pa-needed", new CodeType(paNeeded));
    if (docNeeded != null) {
      coverage.addExtension("doc-needed", new CodeType(docNeeded));
    }
    return coverage;
  }

  private static Patient patient() {
    Patient patient = new Patient();
    patient.setId("p1");
    patient.addName().setFamily("Castillo").addGiven("Ramon");
    return patient;
  }
}
