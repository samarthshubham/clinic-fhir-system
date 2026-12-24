package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.support.GoldenFhir.assertMatchesGolden;
import static io.github.samarthshubham.payer.support.HomeOxygenForm.answer;
import static io.github.samarthshubham.payer.support.HomeOxygenForm.answerHighFlowTest;
import static io.github.samarthshubham.payer.support.HomeOxygenForm.answerPrescription;
import static io.github.samarthshubham.payer.support.HomeOxygenForm.answeredFirstSection;
import static io.github.samarthshubham.payer.support.HomeOxygenForm.form;
import static io.github.samarthshubham.payer.support.HomeOxygenForm.withRestingSaturation;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import io.github.samarthshubham.payer.support.FhirClientStub;
import io.github.samarthshubham.payer.support.HomeOxygenForm;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.IntegerType;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemComponent;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.QuestionnaireResponse.QuestionnaireResponseItemComponent;
import org.hl7.fhir.r4.model.QuestionnaireResponse.QuestionnaireResponseStatus;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class NextQuestionServiceTest {

  private final FhirClientStub payerHapi = new FhirClientStub();
  private final CanonicalResources canonicalResources = new CanonicalResources(payerHapi.client());
  private final NextQuestionService service =
      new NextQuestionService(
          canonicalResources,
          new ValueSetExpansionService(
              payerHapi.client(),
              canonicalResources,
              Clock.fixed(Instant.parse("2026-12-23T08:20:00Z"), ZoneOffset.UTC)));

  @BeforeEach
  void storeTheForm() {
    HomeOxygenForm.store(payerHapi);
  }

  @Test
  void emptyResponseGetsTheFirstSection() {
    QuestionnaireResponse empty = answeredFirstSection();
    empty.setItem(null);
    form(empty).setItem(null);

    QuestionnaireResponse next = service.nextQuestion(empty);

    assertThat(sections(next)).containsExactly("qualifying-test");
    assertThat(next.getStatus()).isEqualTo(QuestionnaireResponseStatus.INPROGRESS);
  }

  @Test
  void answersPickTheNextSections() {
    assertMatchesGolden(
        service.nextQuestion(answeredFirstSection()), "dtr/next-question-output.json");
    assertThat(sections(service.nextQuestion(withRestingSaturation(85))))
        .containsExactly("qualifying-test", "prescription");
    assertThat(sections(service.nextQuestion(withRestingSaturation(93))))
        .containsExactly("qualifying-test", "exertional-test", "prescription");
  }

  @Test
  void lastSectionSaysTheClinicalQuestionsAreComplete() {
    QuestionnaireResponse response = service.nextQuestion(withRestingSaturation(85));

    QuestionnaireResponse last = service.nextQuestion(answerPrescription(response, 5));

    assertThat(sections(last))
        .containsExactly("qualifying-test", "prescription", "high-flow-test", "additional-notes");
    assertThat(form(last).getItem().getLast().getItem().getLast().getLinkId())
        .isEqualTo("clinical-questions-complete");
  }

  @Test
  void responseIsCompletedWhenNoQuestionsAreLeft() {
    QuestionnaireResponse response = service.nextQuestion(withRestingSaturation(85));
    response = service.nextQuestion(answerPrescription(response, 5));

    QuestionnaireResponse completed = service.nextQuestion(answerHighFlowTest(response));

    assertThat(completed.getStatus()).isEqualTo(QuestionnaireResponseStatus.COMPLETED);
    assertThat(sections(completed)).isEqualTo(sections(response));
    assertThat(completed.getItem()).hasSameSizeAs(response.getItem());
  }

  @Test
  void formIsCompletedWithoutReviewerNotes() {
    QuestionnaireResponse response = service.nextQuestion(withRestingSaturation(85));
    response = service.nextQuestion(answerPrescription(response, 5));

    QuestionnaireResponse completed = service.nextQuestion(answerHighFlowTest(response));

    assertThat(completed.getStatus()).isEqualTo(QuestionnaireResponseStatus.COMPLETED);
    assertThat(form(completed).getItem())
        .filteredOn(QuestionnaireItemComponent::getRequired)
        .extracting(QuestionnaireItemComponent::getLinkId)
        .isSubsetOf(
            completed.getItem().stream()
                .map(QuestionnaireResponseItemComponent::getLinkId)
                .toList());
    assertMatchesGolden(completed, "dtr/next-question-completed-output.json");
  }

  @Test
  void aChangedAnswerBringsInTheSectionSkippedBefore() {
    QuestionnaireResponse response = service.nextQuestion(withRestingSaturation(85));
    answerPrescription(response, 2);
    answer(response, "qualifying-test", "resting-oxygen-saturation", new IntegerType(89));

    assertThat(sections(service.nextQuestion(response)))
        .containsExactly(
            "qualifying-test",
            "exertional-test",
            "borderline-result",
            "prescription",
            "additional-notes");
  }

  @Test
  void requiredQuestionsDoNotDependOnTheFormTheClientSends() {
    QuestionnaireResponse response = answeredFirstSection();
    response.getItemFirstRep().getItem().clear();
    form(response).getItemFirstRep().getItem().forEach(question -> question.setRequired(false));

    assertThat(problems(response))
        .containsExactly(
            "Question oxygen-indication needs an answer",
            "Question resting-oxygen-saturation needs an answer",
            "Question resting-test-date needs an answer");
  }

  static Stream<Arguments> invalidAnswers() {
    return Stream.of(
        invalid(
            r -> answer(r, "qualifying-test", "resting-oxygen-saturation", new StringType("low")),
            "Question resting-oxygen-saturation needs an answer of type integer"),
        invalid(
            r -> answer(r, "qualifying-test", "resting-oxygen-saturation", new IntegerType(30)),
            "Question resting-oxygen-saturation is outside its allowed range"),
        invalid(
            r ->
                answer(
                    r,
                    "qualifying-test",
                    "resting-oxygen-saturation",
                    new IntegerType(85),
                    new IntegerType(86)),
            "Question resting-oxygen-saturation takes one answer"),
        invalid(
            r ->
                answer(
                    r,
                    "qualifying-test",
                    "oxygen-indication",
                    new Coding("http://snomed.info/sct", "44054006", null)),
            "Question oxygen-indication needs one of its answer choices"),
        invalid(
            r -> answer(r, "prescription", "portable-system", new BooleanType(true)),
            "Question prescription has not been asked here"),
        invalid(
            r -> r.getItemFirstRep().addAnswer().setValue(new BooleanType(true)),
            "Question qualifying-test does not take an answer"));
  }

  private static Arguments invalid(Consumer<QuestionnaireResponse> change, String problem) {
    return Arguments.of(change, problem);
  }

  @ParameterizedTest
  @MethodSource("invalidAnswers")
  void invalidAnswersAreABadRequest(Consumer<QuestionnaireResponse> change, String problem) {
    QuestionnaireResponse response = answeredFirstSection();
    change.accept(response);

    assertThat(problems(response)).containsExactly(problem);
  }

  @Test
  void answersToASectionThatIsNoLongerEnabledAreABadRequest() {
    QuestionnaireResponse response = service.nextQuestion(withRestingSaturation(93));
    answer(response, "qualifying-test", "resting-oxygen-saturation", new IntegerType(85));
    answer(response, "exertional-test", "improves-with-oxygen", new BooleanType(true));
    answerPrescription(response, 2);

    assertThat(problems(response))
        .containsExactly("Question exertional-test is not enabled but has an answer");
  }

  @Test
  void unknownQuestionnaireIsNotFound() {
    QuestionnaireResponse response = answeredFirstSection();
    form(response).getDerivedFrom().getFirst().setValue(HomeOxygenForm.URL + "|9.0.0");

    assertThatThrownBy(() -> service.nextQuestion(response))
        .isInstanceOf(ResourceNotFoundException.class)
        .hasMessageContaining(HomeOxygenForm.URL + "|9.0.0");
  }

  @Test
  void standardQuestionnaireIsABadRequest() {
    QuestionnaireResponse response = answeredFirstSection();
    form(response)
        .getDerivedFrom()
        .getFirst()
        .setValue("http://praxishealthplan.example/fhir/Questionnaire/polysomnography");

    assertThatThrownBy(() -> service.nextQuestion(response))
        .isInstanceOf(InvalidRequestException.class)
        .hasMessageContaining("is not adaptive");
  }

  @Test
  void responseWithoutAContainedFormIsABadRequest() {
    QuestionnaireResponse response = answeredFirstSection();
    response.setContained(null);

    assertThatThrownBy(() -> service.nextQuestion(response))
        .isInstanceOf(InvalidRequestException.class)
        .hasMessageContaining("contained Questionnaire");
  }

  private List<String> problems(QuestionnaireResponse response) {
    try {
      service.nextQuestion(response);
    } catch (InvalidRequestException e) {
      return ((OperationOutcome) e.getOperationOutcome())
          .getIssue().stream()
              .map(OperationOutcome.OperationOutcomeIssueComponent::getDiagnostics)
              .toList();
    }
    throw new AssertionError("Expected an InvalidRequestException");
  }

  private static List<String> sections(QuestionnaireResponse response) {
    Questionnaire form = form(response);
    return form.getItem().stream().map(QuestionnaireItemComponent::getLinkId).toList();
  }
}
