package io.github.samarthshubham.payer.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import java.util.List;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.junit.jupiter.api.Test;

class QuestionnaireErrorServiceTest {

  private static final String CGM =
      "http://praxishealthplan.example/fhir/Questionnaire/continuous-glucose-monitor|1.0.0";

  private final QuestionnaireErrorService service = new QuestionnaireErrorService();

  @Test
  void reportIsAcknowledgedWithItsIssueCount() {
    OperationOutcome reported = new OperationOutcome();
    reported
        .addIssue()
        .setSeverity(OperationOutcome.IssueSeverity.ERROR)
        .setCode(OperationOutcome.IssueType.PROCESSING)
        .addExpression("Questionnaire.item[1]\nforged")
        .setDiagnostics("Unable to evaluate a Questionnaire expression.");
    reported.addIssue();

    OperationOutcome received = service.record(List.of(CGM), List.of(reported));

    assertThat(received.getIssueFirstRep().getCode())
        .isEqualTo(OperationOutcome.IssueType.INFORMATIONAL);
    assertThat(received.getIssueFirstRep().getDiagnostics())
        .isEqualTo("Praxis Health Plan received 2 issue(s) for " + CGM);
  }

  @Test
  void reportWithoutAQuestionnaireOrIssuesIsABadRequest() {
    assertThatThrownBy(() -> service.record(List.of(), List.of(new OperationOutcome())))
        .isInstanceOf(InvalidRequestException.class);
    assertThatThrownBy(() -> service.record(List.of(CGM), List.of()))
        .isInstanceOf(InvalidRequestException.class);
  }
}
