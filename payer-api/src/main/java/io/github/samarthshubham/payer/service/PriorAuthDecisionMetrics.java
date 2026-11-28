package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.service.ClaimSubmitService.REVIEW_ACTION;
import static io.github.samarthshubham.payer.service.ClaimSubmitService.REVIEW_ACTION_CODE;
import static io.github.samarthshubham.payer.service.ClaimSubmitService.X12_REVIEW_ACTION_SYSTEM;

import ca.uhn.fhir.context.FhirContext;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.ClaimResponse.AdjudicationComponent;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Extension;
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
            .flatMap(PriorAuthDecisionMetrics::reviewCodes)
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

  private static Stream<String> reviewCodes(AdjudicationComponent adjudication) {
    Extension action = adjudication.getExtensionByUrl(REVIEW_ACTION);
    Extension code = action == null ? null : action.getExtensionByUrl(REVIEW_ACTION_CODE);
    return code != null && code.getValue() instanceof CodeableConcept concept
        ? concept.getCoding().stream()
            .filter(
                coding -> X12_REVIEW_ACTION_SYSTEM.equals(coding.getSystem()) && coding.hasCode())
            .map(Coding::getCode)
        : Stream.empty();
  }
}
