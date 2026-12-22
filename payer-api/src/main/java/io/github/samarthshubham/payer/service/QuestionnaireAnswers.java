package io.github.samarthshubham.payer.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.IntPredicate;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.BaseDateTimeType;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DecimalType;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.IntegerType;
import org.hl7.fhir.r4.model.PrimitiveType;
import org.hl7.fhir.r4.model.Questionnaire.EnableWhenBehavior;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemComponent;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemEnableWhenComponent;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemType;
import org.hl7.fhir.r4.model.QuestionnaireResponse.QuestionnaireResponseItemAnswerComponent;
import org.hl7.fhir.r4.model.QuestionnaireResponse.QuestionnaireResponseItemComponent;
import org.hl7.fhir.r4.model.Type;

/** Answers of a QuestionnaireResponse, checked against the questions asked so far. */
final class QuestionnaireAnswers {

  private static final String MIN_VALUE = "http://hl7.org/fhir/StructureDefinition/minValue";
  private static final String MAX_VALUE = "http://hl7.org/fhir/StructureDefinition/maxValue";

  private final List<QuestionnaireResponseItemComponent> responseItems;
  private final Map<String, List<Type>> valuesByLinkId = new HashMap<>();

  QuestionnaireAnswers(List<QuestionnaireResponseItemComponent> responseItems) {
    this.responseItems = responseItems;
    collect(responseItems);
  }

  private void collect(List<QuestionnaireResponseItemComponent> items) {
    for (QuestionnaireResponseItemComponent item : items) {
      for (QuestionnaireResponseItemAnswerComponent answer : item.getAnswer()) {
        if (hasValue(answer)) {
          valuesByLinkId
              .computeIfAbsent(item.getLinkId(), k -> new ArrayList<>())
              .add(answer.getValue());
        }
        collect(answer.getItem());
      }
      collect(item.getItem());
    }
  }

  boolean enables(QuestionnaireItemComponent question) {
    Stream<QuestionnaireItemEnableWhenComponent> conditions = question.getEnableWhen().stream();
    if (!question.hasEnableWhen()) {
      return true;
    }
    return question.getEnableBehavior() == EnableWhenBehavior.ANY
        ? conditions.anyMatch(this::holds)
        : conditions.allMatch(this::holds);
  }

  private boolean holds(QuestionnaireItemEnableWhenComponent condition) {
    List<Type> values = valuesByLinkId.getOrDefault(condition.getQuestion(), List.of());
    Type expected = condition.getAnswer();
    return switch (condition.getOperator()) {
      case EXISTS -> values.isEmpty() != ((BooleanType) expected).booleanValue();
      case EQUAL -> values.stream().anyMatch(value -> same(value, expected));
      case NOT_EQUAL -> values.stream().anyMatch(value -> !same(value, expected));
      case GREATER_THAN -> values.stream().anyMatch(value -> compares(value, expected, c -> c > 0));
      case LESS_THAN -> values.stream().anyMatch(value -> compares(value, expected, c -> c < 0));
      case GREATER_OR_EQUAL ->
          values.stream().anyMatch(value -> compares(value, expected, c -> c >= 0));
      case LESS_OR_EQUAL ->
          values.stream().anyMatch(value -> compares(value, expected, c -> c <= 0));
      case NULL -> false;
    };
  }

  /** What keeps the answers from being valid; names the questions but never the answers. */
  List<String> problems(
      List<QuestionnaireItemComponent> questions, Function<String, List<Coding>> valueSetCodes) {
    List<String> problems = new ArrayList<>();
    check(questions, responseItems, valueSetCodes, problems);
    return problems;
  }

  private void check(
      List<QuestionnaireItemComponent> questions,
      List<QuestionnaireResponseItemComponent> items,
      Function<String, List<Coding>> valueSetCodes,
      List<String> problems) {
    items.stream()
        .map(QuestionnaireResponseItemComponent::getLinkId)
        .filter(linkId -> questions.stream().noneMatch(q -> q.getLinkId().equals(linkId)))
        .forEach(linkId -> problems.add("Question " + linkId + " has not been asked here"));
    for (QuestionnaireItemComponent question : questions) {
      List<QuestionnaireResponseItemComponent> answered =
          items.stream().filter(item -> question.getLinkId().equals(item.getLinkId())).toList();
      if (enables(question)) {
        checkAnswers(question, answered, valueSetCodes, problems);
        check(question.getItem(), nested(answered), valueSetCodes, problems);
      } else if (hasAnswer(answered)) {
        problems.add("Question " + question.getLinkId() + " is not enabled but has an answer");
      }
    }
  }

  private static void checkAnswers(
      QuestionnaireItemComponent question,
      List<QuestionnaireResponseItemComponent> answered,
      Function<String, List<Coding>> valueSetCodes,
      List<String> problems) {
    List<Type> values =
        answered.stream()
            .flatMap(item -> item.getAnswer().stream())
            .filter(QuestionnaireAnswers::hasValue)
            .map(QuestionnaireResponseItemAnswerComponent::getValue)
            .toList();
    String name = "Question " + question.getLinkId();
    if (question.getType() == QuestionnaireItemType.GROUP
        || question.getType() == QuestionnaireItemType.DISPLAY) {
      if (!values.isEmpty()) {
        problems.add(name + " does not take an answer");
      }
      return;
    }
    if (question.getRequired() && values.isEmpty()) {
      problems.add(name + " needs an answer");
    }
    if (!question.getRepeats() && values.size() > 1) {
      problems.add(name + " takes one answer");
    }
    for (Type value : values) {
      if (!hasExpectedType(question, value)) {
        problems.add(name + " needs an answer of type " + question.getType().toCode());
      } else if (!isOffered(question, value, valueSetCodes)) {
        problems.add(name + " needs one of its answer choices");
      } else if (!isInRange(question, value)) {
        problems.add(name + " is outside its allowed range");
      }
    }
  }

  private static boolean hasExpectedType(QuestionnaireItemComponent question, Type value) {
    String type = value.fhirType();
    return switch (question.getType()) {
      case STRING, TEXT -> type.equals("string");
      case URL -> type.equals("uri");
      case CHOICE -> question.hasAnswerOption() || type.equals("Coding");
      case OPENCHOICE -> type.equals("Coding") || type.equals("string");
      default -> type.equalsIgnoreCase(question.getType().toCode());
    };
  }

  private static boolean isOffered(
      QuestionnaireItemComponent question,
      Type value,
      Function<String, List<Coding>> valueSetCodes) {
    if (question.getType() == QuestionnaireItemType.OPENCHOICE && !(value instanceof Coding)) {
      return true;
    }
    if (question.hasAnswerOption()) {
      return question.getAnswerOption().stream().anyMatch(option -> same(option.getValue(), value));
    }
    return !question.hasAnswerValueSet()
        || valueSetCodes.apply(question.getAnswerValueSet()).stream()
            .anyMatch(code -> same(code, value));
  }

  private static boolean isInRange(QuestionnaireItemComponent question, Type value) {
    Extension min = question.getExtensionByUrl(MIN_VALUE);
    Extension max = question.getExtensionByUrl(MAX_VALUE);
    return (min == null || compares(value, (Type) min.getValue(), c -> c >= 0))
        && (max == null || compares(value, (Type) max.getValue(), c -> c <= 0));
  }

  private static List<QuestionnaireResponseItemComponent> nested(
      List<QuestionnaireResponseItemComponent> items) {
    return items.stream()
        .flatMap(
            item ->
                Stream.concat(
                    item.getItem().stream(),
                    item.getAnswer().stream().flatMap(answer -> answer.getItem().stream())))
        .toList();
  }

  private static boolean hasAnswer(List<QuestionnaireResponseItemComponent> items) {
    return items.stream()
            .flatMap(item -> item.getAnswer().stream())
            .anyMatch(QuestionnaireAnswers::hasValue)
        || (!items.isEmpty() && hasAnswer(nested(items)));
  }

  private static boolean hasValue(QuestionnaireResponseItemAnswerComponent answer) {
    return answer.hasValue()
        && (!(answer.getValue() instanceof PrimitiveType<?> primitive) || primitive.hasValue());
  }

  private static boolean same(Type left, Type right) {
    if (left instanceof Coding a && right instanceof Coding b) {
      return a.getCode() != null
          && a.getCode().equals(b.getCode())
          && a.hasSystem() == b.hasSystem()
          && (!a.hasSystem() || a.getSystem().equals(b.getSystem()));
    }
    if (number(left) != null && number(right) != null) {
      return compares(left, right, c -> c == 0);
    }
    return left.fhirType().equals(right.fhirType())
        && Objects.equals(left.primitiveValue(), right.primitiveValue());
  }

  private static boolean compares(Type left, Type right, IntPredicate expected) {
    if (left instanceof BaseDateTimeType a && right instanceof BaseDateTimeType b) {
      return expected.test(a.getValue().compareTo(b.getValue()));
    }
    BigDecimal a = number(left);
    BigDecimal b = number(right);
    return a != null && b != null && expected.test(a.compareTo(b));
  }

  private static BigDecimal number(Type value) {
    return switch (value) {
      case IntegerType integer -> BigDecimal.valueOf(integer.getValue());
      case DecimalType decimal -> decimal.getValue();
      default -> null;
    };
  }
}
