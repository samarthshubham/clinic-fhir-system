package io.github.samarthshubham.clinic.dto;

import java.util.List;

public record FormularyResponse(String planName, List<Drug> drugs) {

  public record Drug(
      String name,
      List<String> tiers,
      Boolean priorAuthorization,
      Boolean quantityLimit,
      List<String> quantityLimitDetails) {}
}
