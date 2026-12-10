package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import java.util.List;
import java.util.stream.Collectors;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.StringType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Receives the DTR error reports clients send about payer Questionnaires and their CQL. Only the
 * Questionnaire, the issue codes and the expression paths are logged: the diagnostics text comes
 * from the client and may hold patient data despite the DTR rule against it.
 */
@Service
public class QuestionnaireErrorService {

  private static final Logger log = LoggerFactory.getLogger(QuestionnaireErrorService.class);

  public OperationOutcome record(List<String> questionnaires, List<OperationOutcome> outcomes) {
    if (questionnaires.isEmpty() || outcomes.isEmpty()) {
      throw new InvalidRequestException(
          "Send the questionnaire canonical and an operationOutcome with the issues");
    }
    List<OperationOutcome.OperationOutcomeIssueComponent> issues =
        outcomes.stream().flatMap(outcome -> outcome.getIssue().stream()).toList();
    for (String questionnaire : questionnaires) {
      for (OperationOutcome.OperationOutcomeIssueComponent issue : issues) {
        log.warn(
            "DTR client reported a {} {} issue for Questionnaire {} at [{}]",
            issue.hasSeverity() ? issue.getSeverity().toCode() : "unknown",
            issue.hasCode() ? issue.getCode().toCode() : "unknown",
            oneLine(questionnaire),
            issue.getExpression().stream()
                .map(StringType::getValue)
                .map(QuestionnaireErrorService::oneLine)
                .collect(Collectors.joining(", ")));
      }
    }
    OperationOutcome received = new OperationOutcome();
    received
        .addIssue()
        .setSeverity(OperationOutcome.IssueSeverity.INFORMATION)
        .setCode(OperationOutcome.IssueType.INFORMATIONAL)
        .setDiagnostics(
            "Praxis Health Plan received "
                + issues.size()
                + " issue(s) for "
                + String.join(", ", questionnaires));
    return received;
  }

  private static String oneLine(String value) {
    return value == null ? "" : value.replaceAll("[\\r\\n]", "_");
  }
}
