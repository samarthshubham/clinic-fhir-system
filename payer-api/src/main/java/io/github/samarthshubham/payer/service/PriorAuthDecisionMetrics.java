package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.context.FhirContext;
import io.github.samarthshubham.payer.mapper.ReviewActions;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.ClaimResponse.AdjudicationComponent;
import org.springframework.stereotype.Component;

@Component
class PriorAuthDecisionMetrics {

  enum Outcome {
    APPROVED("approved"),
    DENIED("denied"),
    PENDED("pended");

    final String label;

    Outcome(String label) {
      this.label = label;
    }
  }

  private final FhirContext fhirContext;
  private final Map<Outcome, Counter> counters = new EnumMap<>(Outcome.class);

  PriorAuthDecisionMetrics(FhirContext fhirContext, MeterRegistry registry) {
    this.fhirContext = fhirContext;
    for (Outcome outcome : Outcome.values()) {
      counters.put(
          outcome,
          Counter.builder("payer.prior.auth.decisions")
              .description("Persisted prior authorization decision events")
              .tag("outcome", outcome.label)
              .register(registry));
    }
  }

  void record(ClaimResponse response) {
    outcome(response).ifPresent(outcome -> counters.get(outcome).increment());
  }

  Optional<Outcome> outcome(ClaimResponse response) {
    Set<String> codes =
        fhirContext
            .newTerser()
            .getAllPopulatedChildElementsOfType(response, AdjudicationComponent.class)
            .stream()
            .flatMap(ReviewActions::codes)
            .collect(Collectors.toSet());
    if (codes.contains("A4")) {
      return Optional.of(Outcome.PENDED);
    }
    if (response.getOutcome() != ClaimResponse.RemittanceOutcome.COMPLETE
        || !Set.of("A1", "A2", "A3", "NA").containsAll(codes)) {
      return Optional.empty();
    }
    if (codes.contains("A3")) {
      return Optional.of(Outcome.DENIED);
    }
    return codes.contains("A1") || codes.contains("A2")
        ? Optional.of(Outcome.APPROVED)
        : Optional.empty();
  }
}
