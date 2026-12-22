package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemComponent;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.ValueSet;
import org.springframework.stereotype.Service;

/** SDC adaptive forms: picks the next questions from the answers given so far. */
@Service
public class NextQuestionService {

  private final CanonicalResources canonicalResources;
  private final ValueSetExpansionService expansions;

  public NextQuestionService(
      CanonicalResources canonicalResources, ValueSetExpansionService expansions) {
    this.canonicalResources = canonicalResources;
    this.expansions = expansions;
  }

  public QuestionnaireResponse nextQuestion(QuestionnaireResponse submitted) {
    QuestionnaireResponse response = submitted.copy();
    Questionnaire form = AdaptiveForm.containedForm(response);
    if (form == null || !form.hasDerivedFrom()) {
      throw new InvalidRequestException(
          "The questionnaire-response needs a contained Questionnaire derived from the adaptive"
              + " Questionnaire being completed");
    }
    List<QuestionnaireItemComponent> allQuestions = questionSet(form).getItem();
    Set<String> asked =
        form.getItem().stream()
            .map(QuestionnaireItemComponent::getLinkId)
            .collect(Collectors.toCollection(HashSet::new));
    QuestionnaireAnswers answers = new QuestionnaireAnswers(response.getItem());
    requireValid(answers.problems(withLinkIds(allQuestions, asked), this::codes));

    Set<String> next = nextQuestions(allQuestions, asked, answers);
    if (next.isEmpty()) {
      return response.setStatus(QuestionnaireResponse.QuestionnaireResponseStatus.COMPLETED);
    }
    asked.addAll(next);
    form.setItem(
        withLinkIds(allQuestions, asked).stream().map(QuestionnaireItemComponent::copy).toList());
    return response.setStatus(QuestionnaireResponse.QuestionnaireResponseStatus.INPROGRESS);
  }

  private Questionnaire questionSet(Questionnaire form) {
    String canonical = form.getDerivedFrom().getFirst().getValue();
    Questionnaire adaptive = questionnaire(canonical);
    if (!AdaptiveForm.isAdaptive(adaptive)) {
      throw new InvalidRequestException("Questionnaire " + canonical + " is not adaptive");
    }
    return questionnaire(AdaptiveForm.questionSet(adaptive));
  }

  private Questionnaire questionnaire(String canonical) {
    return canonicalResources
        .find(Questionnaire.class, canonical)
        .orElseThrow(
            () ->
                new ResourceNotFoundException(
                    "Praxis Health Plan has no Questionnaire " + canonical));
  }

  private List<Coding> codes(String valueSet) {
    return expansions.expand(valueSet, null).getExpansion().getContains().stream()
        .map(NextQuestionService::coding)
        .toList();
  }

  private static Coding coding(ValueSet.ValueSetExpansionContainsComponent concept) {
    return new Coding(concept.getSystem(), concept.getCode(), concept.getDisplay());
  }

  private static List<QuestionnaireItemComponent> withLinkIds(
      List<QuestionnaireItemComponent> questions, Set<String> linkIds) {
    return questions.stream().filter(question -> linkIds.contains(question.getLinkId())).toList();
  }

  /**
   * Every enabled section not asked yet, up to the first one that depends on an answer to a section
   * in the same batch (DTR spec-36: return as many items as possible in a single call).
   */
  private static Set<String> nextQuestions(
      List<QuestionnaireItemComponent> sections, Set<String> asked, QuestionnaireAnswers answers) {
    Set<String> next = new HashSet<>();
    Set<String> unanswered = new HashSet<>();
    for (QuestionnaireItemComponent section : sections) {
      if (asked.contains(section.getLinkId())) {
        continue;
      }
      if (section.getEnableWhen().stream()
          .anyMatch(condition -> unanswered.contains(condition.getQuestion()))) {
        break;
      }
      if (answers.enables(section)) {
        next.add(section.getLinkId());
        linkIds(section).forEach(unanswered::add);
      }
    }
    return next;
  }

  private static Stream<String> linkIds(QuestionnaireItemComponent item) {
    return Stream.concat(
        Stream.of(item.getLinkId()), item.getItem().stream().flatMap(NextQuestionService::linkIds));
  }

  private static void requireValid(List<String> problems) {
    if (problems.isEmpty()) {
      return;
    }
    OperationOutcome outcome = new OperationOutcome();
    problems.forEach(
        problem ->
            outcome
                .addIssue()
                .setSeverity(OperationOutcome.IssueSeverity.ERROR)
                .setCode(OperationOutcome.IssueType.INVALID)
                .setDiagnostics(problem));
    throw new InvalidRequestException("The QuestionnaireResponse is not valid", outcome);
  }
}
