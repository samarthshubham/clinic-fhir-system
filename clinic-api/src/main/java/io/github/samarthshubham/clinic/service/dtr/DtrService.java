package io.github.samarthshubham.clinic.service.dtr;

import static io.github.samarthshubham.clinic.mapper.DocumentationMapper.MANUAL;
import static io.github.samarthshubham.clinic.mapper.DocumentationMapper.OVERRIDE;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.ReferenceClientParam;
import io.github.samarthshubham.clinic.client.DtrClient;
import io.github.samarthshubham.clinic.client.DtrPackage;
import io.github.samarthshubham.clinic.dto.DocumentationItemAnswers;
import io.github.samarthshubham.clinic.dto.DocumentationRequest;
import io.github.samarthshubham.clinic.dto.DocumentationResponse;
import io.github.samarthshubham.clinic.dto.DocumentationValue;
import io.github.samarthshubham.clinic.exception.DocumentationConflictException;
import io.github.samarthshubham.clinic.exception.DocumentationNotFoundException;
import io.github.samarthshubham.clinic.exception.DocumentationValidationException;
import io.github.samarthshubham.clinic.mapper.DocumentationMapper;
import io.github.samarthshubham.clinic.service.CrdService;
import io.github.samarthshubham.clinic.service.ServiceRequestService;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.DecimalType;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.IntegerType;
import org.hl7.fhir.r4.model.PrimitiveType;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemComponent;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemEnableWhenComponent;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemType;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.QuestionnaireResponse.QuestionnaireResponseItemAnswerComponent;
import org.hl7.fhir.r4.model.QuestionnaireResponse.QuestionnaireResponseStatus;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.hl7.fhir.r4.model.Type;
import org.hl7.fhir.r4.model.ValueSet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * DTR documentation for an order. The QuestionnaireResponse is stored in the provider HAPI and
 * linked to the order with the DTR {@code qr-context} extension (the DTR profile forbids {@code
 * basedOn}).
 */
@Slf4j
@Service
public class DtrService {

  private static final String REFERENCE_RESOURCE =
      "http://hl7.org/fhir/StructureDefinition/questionnaire-referenceResource";

  static final int MAX_RESPONSES = 100;

  private final IGenericClient fhirClient;
  private final ServiceRequestService serviceRequestService;
  private final CrdService crdService;
  private final DtrClient dtrClient;
  private final DtrPrepopulationService prepopulationService;
  private final DocumentationMapper documentationMapper;
  private final Clock clock;

  @Autowired
  public DtrService(
      IGenericClient fhirClient,
      ServiceRequestService serviceRequestService,
      CrdService crdService,
      DtrClient dtrClient,
      DtrPrepopulationService prepopulationService,
      DocumentationMapper documentationMapper) {
    this(
        fhirClient,
        serviceRequestService,
        crdService,
        dtrClient,
        prepopulationService,
        documentationMapper,
        Clock.systemUTC());
  }

  DtrService(
      IGenericClient fhirClient,
      ServiceRequestService serviceRequestService,
      CrdService crdService,
      DtrClient dtrClient,
      DtrPrepopulationService prepopulationService,
      DocumentationMapper documentationMapper,
      Clock clock) {
    this.fhirClient = fhirClient;
    this.serviceRequestService = serviceRequestService;
    this.crdService = crdService;
    this.dtrClient = dtrClient;
    this.prepopulationService = prepopulationService;
    this.documentationMapper = documentationMapper;
    this.clock = clock;
  }

  /** The saved response for the order, or a new one prefilled from the chart (not saved). */
  public DocumentationResponse getDocumentation(String serviceRequestId) {
    Form form = load(serviceRequestId);
    if (form.saved() == null) {
      DtrPrepopulationService.Prefilled prefilled = prefill(form);
      return documentationMapper.toResponse(
          serviceRequestId,
          form.questionnairePackage(),
          prefilled.response(),
          prefilled.state().withCandidates(lookupCandidates(form)));
    }
    return documentationMapper.toResponse(
        serviceRequestId,
        form.questionnairePackage(),
        form.saved(),
        state(form, DocumentationMapper.answersByLinkId(form.saved())));
  }

  /**
   * The form with these answers applied and its expressions evaluated against them, without saving
   * anything: calculated answers and enableWhenExpression results for the form as it is edited.
   */
  public DocumentationResponse evaluateDocumentation(
      String serviceRequestId, DocumentationRequest request, String practitionerId) {
    Form form = load(serviceRequestId);
    Prepared prepared = prepare(form, request, practitionerId);
    QuestionnaireResponse response =
        documentationMapper.toFhir(
            serviceRequestId,
            form.patientId(),
            form.coverage().getIdPart(),
            practitionerId,
            form.questionnairePackage(),
            form.saved() == null
                ? QuestionnaireResponseStatus.INPROGRESS
                : form.saved().getStatus(),
            Date.from(clock.instant()));
    if (form.saved() != null) {
      response.setId(form.saved().getIdElement().getIdPart());
    }
    response.setItem(
        DocumentationMapper.responseItems(
            form.questionnairePackage().questionnaire().getItem(), prepared.answers()));
    return documentationMapper.toResponse(
        serviceRequestId, form.questionnairePackage(), response, prepared.state());
  }

  public DocumentationResponse saveDocumentation(
      String serviceRequestId, DocumentationRequest request, String practitionerId) {
    return save(serviceRequestId, request, practitionerId, QuestionnaireResponseStatus.INPROGRESS);
  }

  public DocumentationResponse completeDocumentation(
      String serviceRequestId, DocumentationRequest request, String practitionerId) {
    return save(serviceRequestId, request, practitionerId, QuestionnaireResponseStatus.COMPLETED);
  }

  private DocumentationResponse save(
      String serviceRequestId,
      DocumentationRequest request,
      String practitionerId,
      QuestionnaireResponseStatus status) {
    if (practitionerId == null) {
      throw new DocumentationValidationException(
          "Saving documentation needs a login linked to a Practitioner; this login has no"
              + " practitioner_id");
    }
    Form form = load(serviceRequestId);
    if (form.saved() != null && form.saved().getStatus() == QuestionnaireResponseStatus.COMPLETED) {
      throw new DocumentationConflictException(
          "The documentation for ServiceRequest '" + serviceRequestId + "' is already completed");
    }
    Questionnaire questionnaire = form.questionnairePackage().questionnaire();
    Prepared prepared = prepare(form, request, practitionerId);
    Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers = prepared.answers();
    CodeableConcept signatureType = DocumentationMapper.signatureRequired(questionnaire);
    if (status == QuestionnaireResponseStatus.COMPLETED) {
      List<String> missing = new ArrayList<>();
      collectMissing(questionnaire.getItem(), answers, prepared.enabled(), missing);
      if (!missing.isEmpty()) {
        throw new DocumentationValidationException(
            "Required questions are not answered: " + String.join(", ", missing));
      }
      if (signatureType != null && (request == null || !Boolean.TRUE.equals(request.signed()))) {
        throw new DocumentationValidationException(
            "This documentation needs your signature: confirm that you sign it to complete it");
      }
    }

    QuestionnaireResponse response =
        documentationMapper.toFhir(
            serviceRequestId,
            form.patientId(),
            form.coverage().getIdPart(),
            practitionerId,
            form.questionnairePackage(),
            status,
            Date.from(clock.instant()));
    response.setItem(DocumentationMapper.responseItems(questionnaire.getItem(), answers));
    if (status == QuestionnaireResponseStatus.COMPLETED && signatureType != null) {
      DocumentationMapper.sign(response, signatureType, practitionerId, Date.from(clock.instant()));
    }
    if (form.saved() == null) {
      response.setId(fhirClient.create().resource(response).execute().getId().getIdPart());
    } else {
      response.setId(form.saved().getIdElement().getIdPart());
      fhirClient.update().resource(response).execute();
    }
    return documentationMapper.toResponse(
        serviceRequestId, form.questionnairePackage(), response, prepared.state());
  }

  /**
   * The saved or prefilled answers with the request's changes, its calculated answers, and the
   * answers of disabled items removed.
   */
  private Prepared prepare(Form form, DocumentationRequest request, String practitionerId) {
    Questionnaire questionnaire = form.questionnairePackage().questionnaire();
    Map<String, List<QuestionnaireResponseItemAnswerComponent>> previous =
        DocumentationMapper.answersByLinkId(
            form.saved() != null ? form.saved() : prefill(form).response());
    Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers =
        new LinkedHashMap<>(previous);
    Map<String, QuestionnaireItemComponent> questions = new HashMap<>();
    collectQuestions(questionnaire.getItem(), questions);
    List<DocumentationItemAnswers> changes = request == null ? List.of() : request.answers();
    for (DocumentationItemAnswers change : changes) {
      QuestionnaireItemComponent question = questions.get(change.linkId());
      if (question == null) {
        throw new DocumentationValidationException(
            "The form has no question '" + change.linkId() + "'");
      }
      if (question.getReadOnly()) {
        throw new DocumentationValidationException(
            "Question '" + change.linkId() + "' is read-only");
      }
      if (!question.getRepeats() && change.values().size() > 1) {
        throw new DocumentationValidationException(
            "Question '" + change.linkId() + "' takes one answer");
      }
      List<QuestionnaireResponseItemAnswerComponent> next = new ArrayList<>();
      for (DocumentationValue value : change.values()) {
        Type answerValue =
            documentationMapper.toAnswerValue(question, value, form.questionnairePackage());
        if (change.values().size() > 1 && DocumentationMapper.exclusive(question, answerValue)) {
          throw new DocumentationValidationException(
              "An exclusive answer to '" + change.linkId() + "' cannot be combined with others");
        }
        QuestionnaireResponseItemAnswerComponent answer =
            new QuestionnaireResponseItemAnswerComponent().setValue(answerValue);
        answer.addExtension(
            origin(previous.getOrDefault(change.linkId(), List.of()), answerValue, practitionerId));
        next.add(answer);
      }
      answers.put(change.linkId(), next);
    }

    DtrFormState state = state(form, answers);
    for (DocumentationItemAnswers change : changes) {
      QuestionnaireItemComponent question = questions.get(change.linkId());
      if (question.getType() == QuestionnaireItemType.REFERENCE) {
        requireCandidates(question, answers.get(change.linkId()), state);
      }
    }
    state
        .calculated()
        .forEach(
            (linkId, values) ->
                answers.put(linkId, values.stream().map(DtrService::calculatedAnswer).toList()));
    Set<String> enabled = new HashSet<>();
    dropDisabled(questionnaire.getItem(), answers, enabled, true, state.enabledByExpression());
    return new Prepared(answers, enabled, state);
  }

  private static QuestionnaireResponseItemAnswerComponent calculatedAnswer(Type value) {
    QuestionnaireResponseItemAnswerComponent answer =
        new QuestionnaireResponseItemAnswerComponent().setValue(value.copy());
    answer.addExtension(DocumentationMapper.origin(DocumentationMapper.AUTO_CLIENT, null));
    return answer;
  }

  /** A reference answer must be one the form offers: a candidate or its initial value. */
  private static void requireCandidates(
      QuestionnaireItemComponent question,
      List<QuestionnaireResponseItemAnswerComponent> answers,
      DtrFormState state) {
    Set<String> offered = new HashSet<>();
    state.candidates().getOrDefault(question.getLinkId(), List.of()).stream()
        .filter(Reference.class::isInstance)
        .map(candidate -> ((Reference) candidate).getReference())
        .forEach(offered::add);
    question.getInitial().stream()
        .map(Questionnaire.QuestionnaireItemInitialComponent::getValue)
        .filter(Reference.class::isInstance)
        .map(initial -> ((Reference) initial).getReference())
        .forEach(offered::add);
    for (QuestionnaireResponseItemAnswerComponent answer : answers) {
      String reference = ((Reference) answer.getValue()).getReference();
      if (!offered.contains(reference)) {
        throw new DocumentationValidationException(
            "'"
                + reference
                + "' is not an answer the form offers for '"
                + question.getLinkId()
                + "'");
      }
    }
  }

  private DtrPrepopulationService.Prefilled prefill(Form form) {
    return prepopulationService.prefill(form.questionnairePackage(), form.patientId());
  }

  private DtrFormState state(
      Form form, Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers) {
    return prepopulationService
        .evaluate(form.questionnairePackage(), form.patientId(), answers)
        .withCandidates(lookupCandidates(form));
  }

  /**
   * For reference items with a lookupQuestionnaire that point at QuestionnaireResponses: the
   * patient's completed responses to that Questionnaire.
   */
  private Map<String, List<Type>> lookupCandidates(Form form) {
    Map<String, String> lookups = new HashMap<>();
    collectLookups(form.questionnairePackage().questionnaire().getItem(), lookups);
    if (lookups.isEmpty()) {
      return Map.of();
    }
    List<QuestionnaireResponse> completed =
        responses(form.patientId()).stream()
            .filter(response -> response.getStatus() == QuestionnaireResponseStatus.COMPLETED)
            .toList();
    Map<String, List<Type>> candidates = new HashMap<>();
    lookups.forEach(
        (linkId, lookup) ->
            candidates.put(
                linkId,
                completed.stream()
                    .filter(response -> answers(response, lookup))
                    .map(DtrPrepopulationService::optionValue)
                    .toList()));
    return candidates;
  }

  private static boolean answers(QuestionnaireResponse response, String lookup) {
    String questionnaire = response.getQuestionnaire();
    return questionnaire != null
        && (lookup.contains("|")
            ? lookup.equals(questionnaire)
            : lookup.equals(DocumentationMapper.withoutVersion(questionnaire)));
  }

  private static void collectLookups(
      List<QuestionnaireItemComponent> items, Map<String, String> lookups) {
    for (QuestionnaireItemComponent item : items) {
      Extension lookup = item.getExtensionByUrl(DtrPrepopulationService.LOOKUP_QUESTIONNAIRE);
      boolean responses =
          item.getExtensionsByUrl(REFERENCE_RESOURCE).stream()
              .anyMatch(type -> "QuestionnaireResponse".equals(type.getValue().primitiveValue()));
      if (item.getType() == QuestionnaireItemType.REFERENCE && lookup != null && responses) {
        lookups.put(item.getLinkId(), lookup.getValue().primitiveValue());
      }
      collectLookups(item.getItem(), lookups);
    }
  }

  private Form load(String serviceRequestId) {
    ServiceRequest order = serviceRequestService.findServiceRequest(serviceRequestId);
    String patientId = order.getSubject().getReferenceElement().getIdPart();
    Coverage coverage = crdService.activeCoverageWithPayer(patientId);
    if (coverage == null) {
      throw new DocumentationNotFoundException(
          "ServiceRequest '"
              + serviceRequestId
              + "' has no payer documentation: the patient has no active coverage with the payer");
    }
    DtrPackage questionnairePackage =
        dtrClient
            .questionnairePackage(order, coverage)
            .orElseThrow(
                () ->
                    new DocumentationNotFoundException(
                        "The payer needs no documentation for ServiceRequest '"
                            + serviceRequestId
                            + "'"));
    return new Form(
        order,
        patientId,
        coverage,
        withTerminology(questionnairePackage),
        findSavedResponse(serviceRequestId, patientId));
  }

  /**
   * Adds the ValueSets the package left out, expanded by the form's preferred terminology server
   * when that server is the payer's FHIR endpoint; other servers are not contacted.
   */
  private DtrPackage withTerminology(DtrPackage questionnairePackage) {
    Questionnaire questionnaire = questionnairePackage.questionnaire();
    Extension server = questionnaire.getExtensionByUrl(DocumentationMapper.TERMINOLOGY_SERVER);
    Set<String> present = new HashSet<>();
    questionnairePackage.valueSets().forEach(valueSet -> present.add(valueSet.getUrl()));
    Set<String> missing = new LinkedHashSet<>();
    collectValueSets(questionnaire.getItem(), missing);
    missing.removeIf(canonical -> present.contains(DocumentationMapper.withoutVersion(canonical)));
    if (missing.isEmpty() || server == null) {
      return questionnairePackage;
    }
    String url = server.getValue().primitiveValue();
    if (!dtrClient.isPayerFhirBase(url)) {
      log.info("DTR terminology server {} is not the payer's; its ValueSets are not expanded", url);
      return questionnairePackage;
    }
    List<ValueSet> valueSets = new ArrayList<>(questionnairePackage.valueSets());
    missing.forEach(canonical -> dtrClient.expandValueSet(canonical).ifPresent(valueSets::add));
    return new DtrPackage(
        questionnaire,
        questionnairePackage.response(),
        valueSets,
        questionnairePackage.libraries());
  }

  private static void collectValueSets(List<QuestionnaireItemComponent> items, Set<String> urls) {
    for (QuestionnaireItemComponent item : items) {
      if (item.hasAnswerValueSet() && !item.getAnswerValueSet().startsWith("#")) {
        urls.add(item.getAnswerValueSet());
      }
      Extension units = item.getExtensionByUrl(DocumentationMapper.UNIT_VALUE_SET);
      if (units != null) {
        urls.add(units.getValue().primitiveValue());
      }
      collectValueSets(item.getItem(), urls);
    }
  }

  public QuestionnaireResponse findSavedResponse(String serviceRequestId, String patientId) {
    return responses(patientId).stream()
        .filter(response -> documents(response, serviceRequestId))
        .findFirst()
        .orElse(null);
  }

  private List<QuestionnaireResponse> responses(String patientId) {
    Bundle bundle =
        fhirClient
            .search()
            .forResource(QuestionnaireResponse.class)
            .where(new ReferenceClientParam("subject").hasId("Patient/" + patientId))
            .sort()
            .descending("_lastUpdated")
            .count(MAX_RESPONSES)
            .returnBundle(Bundle.class)
            .execute();
    return bundle.getEntry().stream()
        .map(Bundle.BundleEntryComponent::getResource)
        .filter(QuestionnaireResponse.class::isInstance)
        .map(QuestionnaireResponse.class::cast)
        .toList();
  }

  public static boolean documents(QuestionnaireResponse response, String serviceRequestId) {
    return response.getExtensionsByUrl(DocumentationMapper.QR_CONTEXT).stream()
        .map(Extension::getValue)
        .anyMatch(
            value ->
                value instanceof Reference reference
                    && "ServiceRequest".equals(reference.getReferenceElement().getResourceType())
                    && serviceRequestId.equals(reference.getReferenceElement().getIdPart()));
  }

  private static Extension origin(
      List<QuestionnaireResponseItemAnswerComponent> previous, Type value, String author) {
    for (QuestionnaireResponseItemAnswerComponent answer : previous) {
      Extension origin = answer.getExtensionByUrl(DocumentationMapper.INFORMATION_ORIGIN);
      if (origin != null && sameValue(answer.getValue(), value)) {
        return origin.copy();
      }
    }
    boolean wasPrefilled =
        previous.stream()
            .map(DocumentationMapper::origin)
            .anyMatch(source -> source != null && !MANUAL.equals(source));
    return DocumentationMapper.origin(wasPrefilled ? OVERRIDE : MANUAL, author);
  }

  private static void collectQuestions(
      List<QuestionnaireItemComponent> items, Map<String, QuestionnaireItemComponent> questions) {
    for (QuestionnaireItemComponent item : items) {
      if (item.getType() != QuestionnaireItemType.GROUP
          && item.getType() != QuestionnaireItemType.DISPLAY) {
        questions.put(item.getLinkId(), item);
      }
      collectQuestions(item.getItem(), questions);
    }
  }

  /** Removes the answers of disabled items, in form order, and collects the enabled linkIds. */
  private static void dropDisabled(
      List<QuestionnaireItemComponent> items,
      Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers,
      Set<String> enabled,
      boolean parentEnabled,
      Map<String, Boolean> enabledByExpression) {
    for (QuestionnaireItemComponent item : items) {
      boolean itemEnabled =
          parentEnabled
              && enabledByExpression.getOrDefault(item.getLinkId(), true)
              && isEnabled(item, answers);
      if (itemEnabled) {
        enabled.add(item.getLinkId());
      } else {
        answers.remove(item.getLinkId());
      }
      dropDisabled(item.getItem(), answers, enabled, itemEnabled, enabledByExpression);
    }
  }

  private static boolean isEnabled(
      QuestionnaireItemComponent item,
      Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers) {
    if (!item.hasEnableWhen()) {
      return true;
    }
    boolean any = item.getEnableBehavior() == Questionnaire.EnableWhenBehavior.ANY;
    for (QuestionnaireItemEnableWhenComponent condition : item.getEnableWhen()) {
      boolean met = isMet(condition, answers.getOrDefault(condition.getQuestion(), List.of()));
      if (any && met) {
        return true;
      }
      if (!any && !met) {
        return false;
      }
    }
    return !any;
  }

  private static boolean isMet(
      QuestionnaireItemEnableWhenComponent condition,
      List<QuestionnaireResponseItemAnswerComponent> answers) {
    Type expected = condition.getAnswer();
    if (condition.getOperator() == Questionnaire.QuestionnaireItemOperator.EXISTS) {
      return expected instanceof PrimitiveType<?> flag
          && Boolean.valueOf(flag.getValueAsString()) == !answers.isEmpty();
    }
    if (condition.getOperator() == Questionnaire.QuestionnaireItemOperator.NOT_EQUAL) {
      return answers.stream()
          .map(QuestionnaireResponseItemAnswerComponent::getValue)
          .noneMatch(actual -> sameValue(actual, expected));
    }
    return answers.stream()
        .map(QuestionnaireResponseItemAnswerComponent::getValue)
        .anyMatch(
            actual ->
                switch (condition.getOperator()) {
                  case EQUAL -> sameValue(actual, expected);
                  case GREATER_THAN -> compare(actual, expected) > 0;
                  case LESS_THAN -> compare(actual, expected) < 0;
                  case GREATER_OR_EQUAL -> compare(actual, expected) >= 0;
                  case LESS_OR_EQUAL -> compare(actual, expected) <= 0;
                  case null, default -> false;
                });
  }

  static boolean sameValue(Type a, Type b) {
    if (a instanceof Coding x && b instanceof Coding y) {
      return Objects.equals(x.getSystem(), y.getSystem())
          && Objects.equals(x.getCode(), y.getCode());
    }
    if (number(a) != null && number(b) != null) {
      return number(a).compareTo(number(b)) == 0;
    }
    return a instanceof PrimitiveType<?> x
        && b instanceof PrimitiveType<?> y
        && Objects.equals(x.getValueAsString(), y.getValueAsString());
  }

  /** Compares numbers by value and other primitives (ISO dates) as text; 0 when not comparable. */
  private static int compare(Type a, Type b) {
    if (number(a) != null && number(b) != null) {
      return number(a).compareTo(number(b));
    }
    if (a instanceof PrimitiveType<?> x
        && b instanceof PrimitiveType<?> y
        && x.hasValue()
        && y.hasValue()) {
      return x.getValueAsString().compareTo(y.getValueAsString());
    }
    return 0;
  }

  private static BigDecimal number(Type value) {
    return switch (value) {
      case IntegerType i when i.hasValue() -> BigDecimal.valueOf(i.getValue());
      case DecimalType d when d.hasValue() -> d.getValue();
      case null, default -> null;
    };
  }

  private static void collectMissing(
      List<QuestionnaireItemComponent> items,
      Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers,
      Set<String> enabled,
      List<String> missing) {
    for (QuestionnaireItemComponent item : items) {
      if (!enabled.contains(item.getLinkId()) || item.getType() == QuestionnaireItemType.DISPLAY) {
        continue;
      }
      if (item.getType() == QuestionnaireItemType.GROUP) {
        collectMissing(item.getItem(), answers, enabled, missing);
      } else if (item.getRequired()
          && answers.getOrDefault(item.getLinkId(), List.of()).isEmpty()) {
        missing.add(item.getLinkId());
      }
    }
  }

  private record Prepared(
      Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers,
      Set<String> enabled,
      DtrFormState state) {}

  private record Form(
      ServiceRequest order,
      String patientId,
      Coverage coverage,
      DtrPackage questionnairePackage,
      QuestionnaireResponse saved) {}
}
