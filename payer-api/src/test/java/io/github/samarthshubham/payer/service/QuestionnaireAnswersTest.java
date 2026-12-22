package io.github.samarthshubham.payer.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.DecimalType;
import org.hl7.fhir.r4.model.IntegerType;
import org.hl7.fhir.r4.model.Questionnaire.EnableWhenBehavior;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemComponent;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemOperator;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemType;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Type;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class QuestionnaireAnswersTest {

  @ParameterizedTest
  @CsvSource({
    "=, 4, true", "=, 5, false", "!=, 5, true", "!=, 4, false",
    ">, 3, true", ">, 4, false", "<, 5, true", "<, 4, false",
    ">=, 4, true", ">=, 5, false", "<=, 4, true", "<=, 3, false"
  })
  void numbersAreComparedAcrossIntegerAndDecimal(String operator, String expected, boolean holds) {
    assertThat(enables(new IntegerType(4), operator, new DecimalType(expected))).isEqualTo(holds);
  }

  @Test
  void datesTextAndCodesAreCompared() {
    assertThat(enables(new DateType("2026-12-02"), ">", new DateType("2026-12-01"))).isTrue();
    assertThat(enables(new StringType("a"), "=", new StringType("a"))).isTrue();
    assertThat(enables(new Coding("s", "a", "A"), "=", new Coding("s", "a", null))).isTrue();
    assertThat(enables(new Coding("s", "a", "A"), "=", new Coding("t", "a", "A"))).isFalse();
    assertThat(enables(new StringType("4"), ">", new IntegerType(3))).isFalse();
  }

  @Test
  void existsChecksWhetherTheQuestionHasAnAnswer() {
    assertThat(enables(new IntegerType(4), "exists", new BooleanType(true))).isTrue();
    assertThat(enables(new IntegerType(4), "exists", new BooleanType(false))).isFalse();
    assertThat(enables(null, "exists", new BooleanType(false))).isTrue();
    assertThat(enables(null, "=", new IntegerType(4))).isFalse();
  }

  @Test
  void enableBehaviorDecidesWhetherOneConditionIsEnough() {
    QuestionnaireItemComponent question = question(QuestionnaireItemType.STRING);
    condition(question, "=", new IntegerType(4));
    condition(question, "=", new IntegerType(5));

    question.setEnableBehavior(EnableWhenBehavior.ANY);
    assertThat(answers(new IntegerType(4)).enables(question)).isTrue();
    question.setEnableBehavior(EnableWhenBehavior.ALL);
    assertThat(answers(new IntegerType(4)).enables(question)).isFalse();
  }

  @Test
  void anAnswerWithOnlyADataAbsentReasonCountsAsUnanswered() {
    IntegerType absent = new IntegerType();
    absent.addExtension(
        "http://hl7.org/fhir/StructureDefinition/data-absent-reason", new CodeType("unknown"));
    QuestionnaireItemComponent question = question(QuestionnaireItemType.INTEGER);
    question.addExtension("http://hl7.org/fhir/StructureDefinition/minValue", new IntegerType(50));

    assertThat(enables(absent, ">", new IntegerType(4))).isFalse();
    assertThat(problems(question, absent)).isEmpty();
    assertThat(problems(question.setRequired(true), absent))
        .containsExactly("Question source needs an answer");
  }

  @Test
  void answersMatchTheTypeAndOptionsOfTheirQuestion() {
    QuestionnaireItemComponent option = question(QuestionnaireItemType.CHOICE);
    option.addAnswerOption().setValue(new StringType("At rest"));
    assertThat(problems(option, new StringType("At rest"))).isEmpty();
    assertThat(problems(option, new StringType("Asleep"))).hasSize(1);

    QuestionnaireItemComponent open = question(QuestionnaireItemType.OPENCHOICE);
    open.addAnswerOption().setValue(new Coding("s", "a", "A"));
    assertThat(problems(open, new StringType("Something else"))).isEmpty();
    assertThat(problems(open, new Coding("s", "b", "B"))).hasSize(1);

    assertThat(problems(question(QuestionnaireItemType.TEXT), new StringType("note"))).isEmpty();
    assertThat(problems(question(QuestionnaireItemType.URL), new StringType("note"))).hasSize(1);
    assertThat(problems(question(QuestionnaireItemType.DATE), new DateType("2026-12-02")))
        .isEmpty();
  }

  private static boolean enables(Type answer, String operator, Type expected) {
    QuestionnaireItemComponent question = question(QuestionnaireItemType.STRING);
    condition(question, operator, expected);
    return answers(answer).enables(question);
  }

  private static List<String> problems(QuestionnaireItemComponent question, Type answer) {
    return answers(answer).problems(List.of(question), valueSet -> List.of());
  }

  private static QuestionnaireItemComponent question(QuestionnaireItemType type) {
    return new QuestionnaireItemComponent().setLinkId("source").setType(type);
  }

  private static void condition(
      QuestionnaireItemComponent question, String operator, Type expected) {
    question
        .addEnableWhen()
        .setQuestion("source")
        .setOperator(QuestionnaireItemOperator.fromCode(operator))
        .setAnswer(expected);
  }

  private static QuestionnaireAnswers answers(Type value) {
    QuestionnaireResponse response = new QuestionnaireResponse();
    if (value != null) {
      response.addItem().setLinkId("source").addAnswer().setValue(value);
    }
    return new QuestionnaireAnswers(response.getItem());
  }
}
