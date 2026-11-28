package io.github.samarthshubham.payer.dto;

public record PriorAuthMetricsResponse(
    String period,
    long total,
    Outcome approved,
    Outcome denied,
    Outcome pended,
    Double medianDecisionSeconds) {

  public record Outcome(long count, double percent) {}
}
