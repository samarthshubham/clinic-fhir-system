package io.github.samarthshubham.clinic.dto;

import java.time.OffsetDateTime;

public record PriorAuthResponse(
    String orderId,
    Status status,
    String authorizationNumber,
    String denialReasonCode,
    String denialReason,
    OffsetDateTime decisionDueAt) {

  public enum Status {
    SUBMITTED,
    PENDED,
    DOCUMENTS_REQUESTED,
    APPROVED,
    DENIED,
    NOT_REQUIRED,
    MIXED
  }
}
