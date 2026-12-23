package io.github.samarthshubham.payer.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record PriorAuthReviewResponse(
    String claimId,
    String authorizationReference,
    String disposition,
    boolean pended,
    boolean canRequestDocuments,
    boolean documentsRequested,
    List<ClaimLine> lines,
    List<Answer> answers,
    List<Attachment> attachments,
    Member member,
    Instant decisionDeadline,
    boolean breached,
    String decision) {

  public record Member(
      String id,
      String memberId,
      String name,
      LocalDate dateOfBirth,
      String planName,
      String coverageStatus) {}

  public record ClaimLine(int sequence, String service, String code, Rule rule) {}

  public record Rule(String name, boolean requiresPriorAuth, List<Criterion> criteria) {}

  public record Criterion(String linkId, String operator, String expected, boolean matched) {}

  public record Answer(String linkId, String question, List<String> values) {}

  public record Attachment(String title, String contentType, Integer size, Integer contentIndex) {

    public Attachment(String title, String contentType, Integer size) {
      this(title, contentType, size, null);
    }
  }
}
