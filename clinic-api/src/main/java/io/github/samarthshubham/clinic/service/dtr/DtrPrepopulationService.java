package io.github.samarthshubham.clinic.service.dtr;

import io.github.samarthshubham.clinic.client.DtrPackage;
import io.github.samarthshubham.clinic.mapper.DocumentationMapper;
import io.github.samarthshubham.clinic.service.PatientService;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.hl7.fhir.r4.model.Base;
import org.hl7.fhir.r4.model.BaseDateTimeType;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.DecimalType;
import org.hl7.fhir.r4.model.DomainResource;
import org.hl7.fhir.r4.model.Expression;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.IntegerType;
import org.hl7.fhir.r4.model.Location;
import org.hl7.fhir.r4.model.Organization;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.PrimitiveType;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemComponent;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.QuestionnaireResponse.QuestionnaireResponseItemAnswerComponent;
import org.hl7.fhir.r4.model.QuestionnaireResponse.QuestionnaireResponseItemComponent;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Type;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class DtrPrepopulationService {

  static final String SDC = "http://hl7.org/fhir/uv/sdc/StructureDefinition/";
  static final String LAUNCH_CONTEXT = SDC + "sdc-questionnaire-launchContext";
  static final String VARIABLE = "http://hl7.org/fhir/StructureDefinition/variable";
  static final String INITIAL_EXPRESSION = SDC + "sdc-questionnaire-initialExpression";
  static final String CALCULATED_EXPRESSION = SDC + "sdc-questionnaire-calculatedExpression";
  static final String ENABLE_WHEN_EXPRESSION = SDC + "sdc-questionnaire-enableWhenExpression";
  static final String CANDIDATE_EXPRESSION = SDC + "sdc-questionnaire-candidateExpression";
  static final String CONTEXT_EXPRESSION = SDC + "sdc-questionnaire-contextExpression";
  static final String ITEM_POPULATION_CONTEXT = SDC + "sdc-questionnaire-itemPopulationContext";
  static final String LOOKUP_QUESTIONNAIRE = SDC + "sdc-questionnaire-lookupQuestionnaire";
  static final String INFORMATION_ORIGIN = DocumentationMapper.INFORMATION_ORIGIN;
  static final String AUTO_CLIENT = DocumentationMapper.AUTO_CLIENT;
  private static final Set<String> CONTEXT_VARIABLES =
      Set.of("patient", "questionnaire", "qitem", "resource");
  private static final List<String> LIVE_ITEM_EXTENSIONS =
      List.of(
          CALCULATED_EXPRESSION,
          ENABLE_WHEN_EXPRESSION,
          CANDIDATE_EXPRESSION,
          CONTEXT_EXPRESSION,
          ITEM_POPULATION_CONTEXT,
          LOOKUP_QUESTIONNAIRE);

  private final PatientService patientService;
  private final DtrExpressionEvaluator evaluator;
  private final DtrCqlEvaluator cqlEvaluator;

  public DtrPrepopulationService(
      PatientService patientService,
      DtrExpressionEvaluator evaluator,
      DtrCqlEvaluator cqlEvaluator) {
    this.patientService = patientService;
    this.evaluator = evaluator;
    this.cqlEvaluator = cqlEvaluator;
  }

  /** A new response for the form, prefilled from the chart. */
  public record Prefilled(QuestionnaireResponse response, DtrFormState state) {}

  public QuestionnaireResponse prepopulate(DtrPackage questionnairePackage, String patientId) {
    return prefill(questionnairePackage, patientId).response();
  }

  public Prefilled prefill(DtrPackage questionnairePackage, String patientId) {
    Questionnaire questionnaire = questionnairePackage.questionnaire();
    Evaluation evaluation = new Evaluation(questionnairePackage, patientId);

    QuestionnaireResponse response = new QuestionnaireResponse();
    response.setQuestionnaire(DocumentationMapper.canonical(questionnaire));
    response.setStatus(QuestionnaireResponse.QuestionnaireResponseStatus.INPROGRESS);
    response.setSubject(new Reference("Patient/" + evaluation.patient.getIdPart()));
    response.setItem(evaluation.items(questionnaire.getItem(), evaluation.rootScope));
    if (!hasLiveExpressions(questionnaire)) {
      return new Prefilled(response, DtrFormState.NONE);
    }
    DtrFormState state = evaluation.state(DocumentationMapper.answersByLinkId(response));
    state
        .calculated()
        .forEach(
            (linkId, values) ->
                setAnswers(
                    response.getItem(),
                    linkId,
                    values.stream().map(DtrPrepopulationService::prefilled).toList()));
    return new Prefilled(response, state);
  }

  /** What the form's expressions give for these answers; the answers are not changed. */
  public DtrFormState evaluate(
      DtrPackage questionnairePackage,
      String patientId,
      Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers) {
    if (!hasLiveExpressions(questionnairePackage.questionnaire())) {
      return DtrFormState.NONE;
    }
    return new Evaluation(questionnairePackage, patientId).state(answers);
  }

  public static boolean hasLiveExpressions(Questionnaire questionnaire) {
    return questionnaire.hasExtension(ITEM_POPULATION_CONTEXT)
        || hasLiveItems(questionnaire.getItem());
  }

  private static boolean hasLiveItems(List<QuestionnaireItemComponent> items) {
    return items.stream()
        .anyMatch(
            item ->
                LIVE_ITEM_EXTENSIONS.stream().anyMatch(item::hasExtension)
                    || hasLiveItems(item.getItem()));
  }

  private static boolean hasPatientLaunchContext(Questionnaire questionnaire) {
    return questionnaire.getExtensionsByUrl(LAUNCH_CONTEXT).stream()
        .map(context -> context.getExtensionByUrl("name"))
        .anyMatch(
            name ->
                name != null
                    && name.getValue() instanceof Coding coding
                    && "patient".equals(coding.getCode()));
  }

  private static void setAnswers(
      List<QuestionnaireResponseItemComponent> items,
      String linkId,
      List<QuestionnaireResponseItemAnswerComponent> answers) {
    for (QuestionnaireResponseItemComponent item : items) {
      if (linkId.equals(item.getLinkId())) {
        item.setAnswer(new ArrayList<>(answers));
      }
      setAnswers(item.getItem(), linkId, answers);
    }
  }

  private final class Evaluation {

    private final DtrPackage questionnairePackage;
    private final Questionnaire questionnaire;
    private final Patient patient;
    private final Map<String, List<Base>> rootScope = new HashMap<>();

    Evaluation(DtrPackage questionnairePackage, String patientId) {
      this.questionnairePackage = questionnairePackage;
      this.questionnaire = questionnairePackage.questionnaire();
      this.patient = patientService.findPatient(patientId).copy();
      patient.setId(patient.getIdElement().getIdPart());
      rootScope.put("questionnaire", List.of(questionnaire));
      if (hasPatientLaunchContext(questionnaire)) {
        rootScope.put("patient", List.of(patient));
      }
      addVariables(questionnaire, rootScope, null);
      addPopulationContext(
          questionnaire.getExtensionsByUrl(ITEM_POPULATION_CONTEXT), rootScope, null);
    }

    private List<Base> evaluate(Expression expression, Map<String, List<Base>> scope) {
      return DtrCqlEvaluator.isCql(expression)
          ? cqlEvaluator.evaluate(questionnairePackage, expression, scope)
          : evaluator.evaluate(expression, scope);
    }

    void addVariables(DomainResource owner, Map<String, List<Base>> scope, String linkId) {
      addVariables(owner.getExtensionsByUrl(VARIABLE), scope, linkId);
    }

    private void addVariables(
        List<Extension> variables, Map<String, List<Base>> scope, String linkId) {
      for (Extension variable : variables) {
        addNamed(variable, "variable", scope, linkId);
      }
    }

    private void addPopulationContext(
        List<Extension> extensions, Map<String, List<Base>> scope, String linkId) {
      for (Extension context : extensions) {
        addNamed(context, "itemPopulationContext", scope, linkId);
      }
    }

    private void addNamed(
        Extension extension, String kind, Map<String, List<Base>> scope, String linkId) {
      if (!(extension.getValue() instanceof Expression expression) || !expression.hasName()) {
        return;
      }
      if (CONTEXT_VARIABLES.contains(expression.getName())) {
        logFailure(
            kind + " " + expression.getName(),
            linkId,
            new IllegalArgumentException("Context variables cannot be redefined"));
        return;
      }
      try {
        scope.put(expression.getName(), evaluate(expression, scope));
      } catch (RuntimeException e) {
        scope.put(expression.getName(), List.of());
        logFailure(kind + " " + expression.getName(), linkId, e);
      }
    }

    private Map<String, List<Base>> itemScope(
        QuestionnaireItemComponent question, Map<String, List<Base>> parentScope) {
      Map<String, List<Base>> scope = new HashMap<>(parentScope);
      scope.put("qitem", List.of(question));
      addVariables(question.getExtensionsByUrl(VARIABLE), scope, question.getLinkId());
      addPopulationContext(
          question.getExtensionsByUrl(ITEM_POPULATION_CONTEXT), scope, question.getLinkId());
      return scope;
    }

    List<QuestionnaireResponseItemComponent> items(
        List<QuestionnaireItemComponent> questions, Map<String, List<Base>> parentScope) {
      List<QuestionnaireResponseItemComponent> items = new ArrayList<>();
      for (QuestionnaireItemComponent question : questions) {
        if (question.getType() == Questionnaire.QuestionnaireItemType.DISPLAY) {
          continue;
        }
        Map<String, List<Base>> scope = itemScope(question, parentScope);
        QuestionnaireResponseItemComponent item =
            new QuestionnaireResponseItemComponent()
                .setLinkId(question.getLinkId())
                .setText(question.getText());
        if (question.getType() == Questionnaire.QuestionnaireItemType.GROUP) {
          item.setItem(items(question.getItem(), scope));
        } else {
          initialAnswers(question, scope).forEach(item::addAnswer);
        }
        items.add(item);
      }
      return items;
    }

    private List<QuestionnaireResponseItemAnswerComponent> initialAnswers(
        QuestionnaireItemComponent question, Map<String, List<Base>> scope) {
      Extension initial = question.getExtensionByUrl(INITIAL_EXPRESSION);
      if (initial == null || !(initial.getValue() instanceof Expression expression)) {
        return Stream.concat(
                question.getInitial().stream()
                    .filter(Questionnaire.QuestionnaireItemInitialComponent::hasValue)
                    .map(Questionnaire.QuestionnaireItemInitialComponent::getValue),
                question.getAnswerOption().stream()
                    .filter(
                        Questionnaire.QuestionnaireItemAnswerOptionComponent::getInitialSelected)
                    .map(Questionnaire.QuestionnaireItemAnswerOptionComponent::getValue))
            .map(value -> prefilled(value.copy()))
            .toList();
      }
      try {
        return answers(question, evaluate(expression, scope));
      } catch (RuntimeException e) {
        logFailure("initialExpression", question.getLinkId(), e);
        return List.of();
      }
    }

    private List<QuestionnaireResponseItemAnswerComponent> answers(
        QuestionnaireItemComponent question, List<Base> results) {
      List<Base> used = question.getRepeats() ? results : results.stream().limit(1).toList();
      List<QuestionnaireResponseItemAnswerComponent> answers = new ArrayList<>();
      for (Base result : used) {
        answers.add(prefilled(answerValue(question.getType(), result)));
      }
      return answers;
    }

    /**
     * Calculated answers first, in form order, each seen by the expressions after it; then each
     * enableWhenExpression against the calculated answers.
     */
    DtrFormState state(Map<String, List<QuestionnaireResponseItemAnswerComponent>> current) {
      Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers =
          new LinkedHashMap<>(current);
      Map<String, List<Type>> calculated = new HashMap<>();
      Map<String, Boolean> enabled = new HashMap<>();
      Map<String, List<Type>> candidates = new HashMap<>();
      Map<String, List<DtrFormState.Context>> contexts = new HashMap<>();
      walk(
          questionnaire.getItem(),
          rootScope,
          answers,
          (question, scope) -> {
            candidates(question, scope, candidates);
            contexts(question, scope, contexts);
            calculate(question, scope, answers, calculated);
          });
      walk(
          questionnaire.getItem(),
          rootScope,
          answers,
          (question, scope) -> enableWhen(question, scope, enabled));
      return new DtrFormState(calculated, enabled, candidates, contexts);
    }

    private void walk(
        List<QuestionnaireItemComponent> questions,
        Map<String, List<Base>> parentScope,
        Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers,
        BiConsumer<QuestionnaireItemComponent, Map<String, List<Base>>> visit) {
      for (QuestionnaireItemComponent question : questions) {
        Map<String, List<Base>> withResponse = new HashMap<>(parentScope);
        withResponse.put("resource", List.of(response(answers)));
        Map<String, List<Base>> scope = itemScope(question, withResponse);
        visit.accept(question, scope);
        walk(question.getItem(), scope, answers, visit);
      }
    }

    private QuestionnaireResponse response(
        Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers) {
      QuestionnaireResponse response = new QuestionnaireResponse();
      response.setQuestionnaire(DocumentationMapper.canonical(questionnaire));
      response.setStatus(QuestionnaireResponse.QuestionnaireResponseStatus.INPROGRESS);
      response.setSubject(new Reference("Patient/" + patient.getIdPart()));
      response.setItem(DocumentationMapper.responseItems(questionnaire.getItem(), answers));
      return response;
    }

    private void calculate(
        QuestionnaireItemComponent question,
        Map<String, List<Base>> scope,
        Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers,
        Map<String, List<Type>> calculated) {
      Expression expression = expression(question, CALCULATED_EXPRESSION);
      if (expression == null) {
        return;
      }
      List<QuestionnaireResponseItemAnswerComponent> values;
      try {
        values = answers(question, evaluate(expression, scope));
      } catch (RuntimeException e) {
        logFailure("calculatedExpression", question.getLinkId(), e);
        values = List.of();
      }
      answers.put(question.getLinkId(), values);
      calculated.put(
          question.getLinkId(),
          values.stream().map(QuestionnaireResponseItemAnswerComponent::getValue).toList());
    }

    private void enableWhen(
        QuestionnaireItemComponent question,
        Map<String, List<Base>> scope,
        Map<String, Boolean> enabled) {
      Expression expression = expression(question, ENABLE_WHEN_EXPRESSION);
      if (expression == null) {
        return;
      }
      try {
        List<Base> result = evaluate(expression, scope);
        enabled.put(
            question.getLinkId(),
            result.size() == 1
                && result.getFirst() instanceof BooleanType flag
                && flag.booleanValue());
      } catch (RuntimeException e) {
        logFailure("enableWhenExpression", question.getLinkId(), e);
        enabled.put(question.getLinkId(), false);
      }
    }

    private void candidates(
        QuestionnaireItemComponent question,
        Map<String, List<Base>> scope,
        Map<String, List<Type>> candidates) {
      Expression expression = expression(question, CANDIDATE_EXPRESSION);
      if (expression == null) {
        return;
      }
      try {
        candidates.put(
            question.getLinkId(),
            evaluate(expression, scope).stream()
                .map(DtrPrepopulationService::optionValue)
                .filter(Objects::nonNull)
                .toList());
      } catch (RuntimeException e) {
        logFailure("candidateExpression", question.getLinkId(), e);
      }
    }

    private void contexts(
        QuestionnaireItemComponent question,
        Map<String, List<Base>> scope,
        Map<String, List<DtrFormState.Context>> contexts) {
      for (Extension context : question.getExtensionsByUrl(CONTEXT_EXPRESSION)) {
        Extension label = context.getExtensionByUrl("label");
        Extension expression = context.getExtensionByUrl("expression");
        if (expression == null || !(expression.getValue() instanceof Expression value)) {
          continue;
        }
        try {
          List<String> values =
              evaluate(value, scope).stream().map(DtrPrepopulationService::text).toList();
          contexts
              .computeIfAbsent(question.getLinkId(), k -> new ArrayList<>())
              .add(
                  new DtrFormState.Context(
                      label == null ? null : label.getValue().primitiveValue(), values));
        } catch (RuntimeException e) {
          logFailure("contextExpression", question.getLinkId(), e);
        }
      }
    }

    private void logFailure(String what, String linkId, RuntimeException e) {
      log.warn(
          "DTR expression: {} failed (questionnaire {}, linkId {}): {}",
          what,
          questionnaire.getIdElement().getIdPart(),
          linkId,
          e.getClass().getSimpleName());
    }
  }

  private static Expression expression(QuestionnaireItemComponent question, String url) {
    Extension extension = question.getExtensionByUrl(url);
    return extension != null && extension.getValue() instanceof Expression expression
        ? expression
        : null;
  }

  /** An answer option for an expression result: resources become references to them. */
  static Type optionValue(Base result) {
    return switch (result) {
      case Resource resource ->
          new Reference(resource.fhirType() + "/" + resource.getIdElement().getIdPart())
              .setDisplay(display(resource));
      case CodeableConcept concept when concept.hasCoding() -> concept.getCodingFirstRep().copy();
      case Coding coding -> coding.copy();
      case Reference reference -> reference.copy();
      case PrimitiveType<?> primitive -> primitive.copy();
      default -> null;
    };
  }

  static String display(Resource resource) {
    return switch (resource) {
      case Condition condition -> text(condition.getCode());
      case QuestionnaireResponse response ->
          response.hasAuthored()
              ? "Completed " + day(response.getAuthoredElement().getValueAsString())
              : "Completed documentation";
      case Location location -> location.getName();
      case Organization organization -> organization.getName();
      default -> resource.fhirType() + "/" + resource.getIdElement().getIdPart();
    };
  }

  private static String day(String dateTime) {
    return dateTime.substring(0, Math.min(dateTime.length(), 10));
  }

  static String text(Base value) {
    return switch (value) {
      case Resource resource -> display(resource);
      case CodeableConcept concept ->
          concept.hasText()
              ? concept.getText()
              : concept.getCoding().stream()
                  .findFirst()
                  .map(DtrPrepopulationService::text)
                  .orElse("");
      case Coding coding -> coding.hasDisplay() ? coding.getDisplay() : coding.getCode();
      case Quantity quantity -> quantity.getValue().toPlainString() + " " + quantity.getUnit();
      case PrimitiveType<?> primitive -> primitive.getValueAsString();
      default -> value.fhirType();
    };
  }

  private static QuestionnaireResponseItemAnswerComponent prefilled(Type value) {
    QuestionnaireResponseItemAnswerComponent answer =
        new QuestionnaireResponseItemAnswerComponent().setValue(value);
    Extension origin = answer.addExtension().setUrl(INFORMATION_ORIGIN);
    origin.addExtension("source", new CodeType(AUTO_CLIENT));
    return answer;
  }

  static Type answerValue(Questionnaire.QuestionnaireItemType type, Base result) {
    Type value =
        switch (type) {
          case BOOLEAN -> result instanceof BooleanType ? (Type) result : null;
          case INTEGER -> result instanceof IntegerType ? (Type) result : null;
          case DECIMAL ->
              result instanceof DecimalType || result instanceof IntegerType
                  ? new DecimalType(((PrimitiveType<?>) result).getValueAsString())
                  : null;
          case DATE ->
              result instanceof BaseDateTimeType date
                  ? new DateType(
                      date.getValueAsString()
                          .substring(0, Math.min(date.getValueAsString().length(), 10)))
                  : null;
          case DATETIME ->
              result instanceof BaseDateTimeType date
                  ? new DateTimeType(date.getValueAsString())
                  : null;
          case STRING, TEXT ->
              result instanceof PrimitiveType<?> primitive
                  ? new StringType(primitive.getValueAsString())
                  : null;
          case CHOICE -> result instanceof Coding ? (Type) result : null;
          case OPENCHOICE ->
              result instanceof Coding
                  ? (Type) result
                  : result instanceof PrimitiveType<?> primitive
                      ? new StringType(primitive.getValueAsString())
                      : null;
          case QUANTITY -> result instanceof Quantity ? (Type) result : null;
          case REFERENCE ->
              result instanceof Reference || result instanceof Resource
                  ? optionValue(result)
                  : null;
          default -> null;
        };
    if (value == null) {
      throw new IllegalArgumentException(
          "Result type " + result.fhirType() + " does not fit item type " + type.toCode());
    }
    return value.copy();
  }
}
