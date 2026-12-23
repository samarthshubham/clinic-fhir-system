package io.github.samarthshubham.clinic.service;

import ca.uhn.fhir.model.api.Include;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.TokenClientParam;
import io.github.samarthshubham.clinic.dto.CoverageInformation;
import io.github.samarthshubham.clinic.dto.OrderWorklistItem;
import io.github.samarthshubham.clinic.dto.OrderWorklistItem.Documentation;
import io.github.samarthshubham.clinic.dto.OrderWorklistItem.DocumentationStatus;
import io.github.samarthshubham.clinic.dto.OrderWorklistItem.NextStep;
import io.github.samarthshubham.clinic.dto.OrderWorklistItem.PriorAuth;
import io.github.samarthshubham.clinic.dto.OrderWorklistItem.PriorAuthStatus;
import io.github.samarthshubham.clinic.dto.OrderWorklistResponse;
import io.github.samarthshubham.clinic.dto.PatientResponse;
import io.github.samarthshubham.clinic.dto.ServiceRequestResponse;
import io.github.samarthshubham.clinic.mapper.DocumentationMapper;
import io.github.samarthshubham.clinic.mapper.PatientMapper;
import io.github.samarthshubham.clinic.mapper.ServiceRequestMapper;
import io.github.samarthshubham.clinic.service.dtr.DtrService;
import io.github.samarthshubham.clinic.service.pas.PasDecisionService;
import io.github.samarthshubham.clinic.service.pas.PasDecisionService.OrderAuthorization;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class OrderWorklistService {

  private static final int SEARCH_PAGE_SIZE = 200;
  private static final List<String> PRIOR_AUTH_NEEDED = List.of("auth-needed", "performpa");

  private final IGenericClient fhirClient;
  private final ServiceRequestMapper serviceRequestMapper;
  private final PatientMapper patientMapper;
  private final PasDecisionService priorAuths;
  private final Clock clock;

  @Autowired
  public OrderWorklistService(
      IGenericClient fhirClient,
      ServiceRequestMapper serviceRequestMapper,
      PatientMapper patientMapper,
      PasDecisionService priorAuths) {
    this(fhirClient, serviceRequestMapper, patientMapper, priorAuths, Clock.systemUTC());
  }

  OrderWorklistService(
      IGenericClient fhirClient,
      ServiceRequestMapper serviceRequestMapper,
      PatientMapper patientMapper,
      PasDecisionService priorAuths,
      Clock clock) {
    this.fhirClient = fhirClient;
    this.serviceRequestMapper = serviceRequestMapper;
    this.patientMapper = patientMapper;
    this.priorAuths = priorAuths;
    this.clock = clock;
  }

  public OrderWorklistResponse worklist(String view) {
    List<OrderWorklistItem> orders = orders();
    var counts =
        new OrderWorklistResponse.Counts(
            count(orders, OrderWorklistService::needsAction),
            count(orders, OrderWorklistService::awaitingPayer),
            count(orders, OrderWorklistService::open),
            count(orders, OrderWorklistService::completed));
    Predicate<OrderWorklistItem> inView =
        switch (view) {
          case "needs-action" -> OrderWorklistService::needsAction;
          case "awaiting-payer" -> OrderWorklistService::awaitingPayer;
          case "open" -> OrderWorklistService::open;
          case "completed" -> OrderWorklistService::completed;
          default -> throw new IllegalArgumentException("Unknown worklist view " + view);
        };
    return new OrderWorklistResponse(orders.stream().filter(inView).toList(), counts);
  }

  private static int count(List<OrderWorklistItem> orders, Predicate<OrderWorklistItem> view) {
    return (int) orders.stream().filter(view).count();
  }

  private static boolean open(OrderWorklistItem order) {
    return "active".equals(order.status());
  }

  private static boolean completed(OrderWorklistItem order) {
    return "completed".equals(order.status());
  }

  private static boolean needsAction(OrderWorklistItem order) {
    return open(order) && order.nextStep() != NextStep.VIEW;
  }

  private static boolean awaitingPayer(OrderWorklistItem order) {
    PriorAuth auth = order.priorAuth();
    return open(order)
        && (auth.overdue()
            || auth.status() == PriorAuthStatus.PENDED
            || auth.status() == PriorAuthStatus.SUBMITTED);
  }

  private List<OrderWorklistItem> orders() {
    Bundle first =
        fhirClient
            .search()
            .forResource(ServiceRequest.class)
            .where(new TokenClientParam("status").exactly().codes("active", "completed"))
            .include(new Include("ServiceRequest:patient"))
            .count(SEARCH_PAGE_SIZE)
            .returnBundle(Bundle.class)
            .execute();
    List<Resource> found = FhirPages.resources(fhirClient, first, Resource.class);
    Map<String, PatientResponse> patients =
        found.stream()
            .filter(Patient.class::isInstance)
            .map(Patient.class::cast)
            .map(patientMapper::toResponse)
            .collect(Collectors.toMap(PatientResponse::id, Function.identity(), (a, b) -> a));
    Map<String, List<QuestionnaireResponse>> responses = responsesByPatient();
    Map<String, OrderAuthorization> authorizations = priorAuths.authorizationsByOrder();
    return found.stream()
        .filter(ServiceRequest.class::isInstance)
        .map(ServiceRequest.class::cast)
        .map(serviceRequestMapper::toResponse)
        .map(
            order ->
                item(
                    order,
                    patients.get(order.patientId()),
                    responses.getOrDefault(order.patientId(), List.of()),
                    authorizations.get(order.id())))
        .sorted(
            Comparator.comparing(
                    OrderWorklistItem::authoredOn, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(OrderWorklistItem::orderId))
        .toList();
  }

  private Map<String, List<QuestionnaireResponse>> responsesByPatient() {
    Bundle first =
        fhirClient
            .search()
            .forResource(QuestionnaireResponse.class)
            .sort()
            .descending("_lastUpdated")
            .count(SEARCH_PAGE_SIZE)
            .returnBundle(Bundle.class)
            .execute();
    return FhirPages.resources(fhirClient, first, QuestionnaireResponse.class).stream()
        .filter(response -> response.getSubject().getReferenceElement().hasIdPart())
        .collect(
            Collectors.groupingBy(
                response -> response.getSubject().getReferenceElement().getIdPart()));
  }

  private OrderWorklistItem item(
      ServiceRequestResponse order,
      PatientResponse patient,
      List<QuestionnaireResponse> responses,
      OrderAuthorization authorization) {
    Documentation documentation = documentation(order, responses);
    PriorAuth priorAuth =
        priorAuth(
            order,
            authorization != null && Objects.equals(authorization.patientId(), order.patientId())
                ? authorization
                : null);
    return new OrderWorklistItem(
        order.id(),
        order.patientId(),
        patient == null ? null : fullName(patient),
        order.display(),
        order.codeSystem(),
        order.code(),
        order.category(),
        order.status(),
        order.priority(),
        order.authoredOn(),
        order.coverage(),
        documentation,
        priorAuth,
        nextStep(order.status(), documentation.status(), priorAuth));
  }

  private static Documentation documentation(
      ServiceRequestResponse order, List<QuestionnaireResponse> responses) {
    QuestionnaireResponse saved =
        responses.stream()
            .filter(response -> DtrService.documents(response, order.id()))
            .findFirst()
            .orElse(null);
    if (saved != null && saved.hasStatus()) {
      switch (saved.getStatus()) {
        case COMPLETED, AMENDED -> {
          return new Documentation(DocumentationStatus.COMPLETE, null);
        }
        case INPROGRESS -> {
          return new Documentation(
              DocumentationStatus.IN_PROGRESS, DocumentationMapper.answersByLinkId(saved).size());
        }
        default -> {}
      }
    }
    return new Documentation(
        documentationNeeded(order.coverage())
            ? DocumentationStatus.NOT_STARTED
            : DocumentationStatus.NOT_NEEDED,
        null);
  }

  private static boolean documentationNeeded(CoverageInformation coverage) {
    return coverage != null
        && coverage.docNeeded() != null
        && !"no-doc".equals(coverage.docNeeded());
  }

  private PriorAuth priorAuth(ServiceRequestResponse order, OrderAuthorization authorization) {
    if (authorization == null) {
      boolean needed =
          order.coverage() != null
              && order.coverage().paNeeded() != null
              && PRIOR_AUTH_NEEDED.contains(order.coverage().paNeeded())
              && !"not-covered".equals(order.coverage().covered());
      return new PriorAuth(
          needed ? PriorAuthStatus.NOT_SENT : PriorAuthStatus.NOT_NEEDED,
          null,
          false,
          null,
          null,
          null);
    }
    var response = authorization.response();
    OffsetDateTime due = response.decisionDueAt();
    return new PriorAuth(
        PriorAuthStatus.valueOf(response.status().name()),
        due,
        due != null && !clock.instant().isBefore(due.toInstant()),
        response.authorizationNumber(),
        authorization.documentsRequestedOn(),
        authorization.documentRequestAlertId());
  }

  private static NextStep nextStep(
      String orderStatus, DocumentationStatus documentation, PriorAuth priorAuth) {
    if (!"active".equals(orderStatus)) {
      return NextStep.VIEW;
    }
    if (priorAuth.status() == PriorAuthStatus.DOCUMENTS_REQUESTED) {
      return NextStep.ATTACH_DOCUMENTS;
    }
    if (documentation == DocumentationStatus.NOT_STARTED
        || documentation == DocumentationStatus.IN_PROGRESS) {
      return NextStep.CONTINUE_DOCUMENTATION;
    }
    return priorAuth.status() == PriorAuthStatus.NOT_SENT
        ? NextStep.SUBMIT_PRIOR_AUTH
        : NextStep.VIEW;
  }

  private static String fullName(PatientResponse patient) {
    String name =
        Stream.of(patient.firstName(), patient.lastName())
            .filter(Objects::nonNull)
            .collect(Collectors.joining(" "));
    return name.isEmpty() ? null : name;
  }
}
