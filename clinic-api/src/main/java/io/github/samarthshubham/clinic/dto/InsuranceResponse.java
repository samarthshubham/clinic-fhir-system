package io.github.samarthshubham.clinic.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record InsuranceResponse(
    Coverage coverage, List<PriorAuthorization> priorAuthorizations, List<Claim> claims) {

  public record Coverage(
      String payerName,
      String planName,
      String memberId,
      String status,
      LocalDate periodStart,
      LocalDate periodEnd) {}

  public record PriorAuthorization(
      String id, String reference, List<String> services, String status, LocalDate updatedOn) {}

  public record Claim(
      String id,
      List<String> services,
      LocalDate serviceDate,
      String status,
      Amount billed,
      Amount paid) {}

  public record Amount(BigDecimal value, String currency) {}
}
