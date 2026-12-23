package io.github.samarthshubham.clinic.dto;

import java.util.List;

public record OrderWorklistResponse(List<OrderWorklistItem> items, Counts counts) {

  public record Counts(int needsAction, int awaitingPayer, int open, int completed) {}
}
