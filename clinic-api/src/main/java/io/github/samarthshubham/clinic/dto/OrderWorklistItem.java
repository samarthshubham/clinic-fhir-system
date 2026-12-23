package io.github.samarthshubham.clinic.dto;

import java.time.LocalDate;
import java.time.OffsetDateTime;

public record OrderWorklistItem(
    String orderId,
    String patientId,
    String patientName,
    String display,
    String codeSystem,
    String code,
    String category,
    String status,
    String priority,
    LocalDate authoredOn,
    CoverageInformation coverage,
    Documentation documentation,
    PriorAuth priorAuth,
    NextStep nextStep) {

  public enum DocumentationStatus {
    NOT_NEEDED,
    NOT_STARTED,
    IN_PROGRESS,
    COMPLETE
  }

  public record Documentation(DocumentationStatus status, Integer answeredCount) {}

  public enum PriorAuthStatus {
    NOT_NEEDED,
    NOT_SENT,
    SUBMITTED,
    PENDED,
    DOCUMENTS_REQUESTED,
    APPROVED,
    DENIED,
    NOT_REQUIRED,
    MIXED
  }

  public record PriorAuth(
      PriorAuthStatus status,
      OffsetDateTime decisionDueAt,
      boolean overdue,
      String authorizationNumber,
      LocalDate documentsRequestedOn,
      String documentRequestAlertId) {}

  public enum NextStep {
    CONTINUE_DOCUMENTATION,
    SUBMIT_PRIOR_AUTH,
    ATTACH_DOCUMENTS,
    VIEW
  }
}
