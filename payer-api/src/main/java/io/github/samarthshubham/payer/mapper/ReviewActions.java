package io.github.samarthshubham.payer.mapper;

import static io.github.samarthshubham.payer.service.ClaimSubmitService.REVIEW_ACTION;
import static io.github.samarthshubham.payer.service.ClaimSubmitService.REVIEW_ACTION_CODE;
import static io.github.samarthshubham.payer.service.ClaimSubmitService.X12_REVIEW_ACTION_SYSTEM;

import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.ClaimResponse.AdjudicationComponent;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Extension;

public final class ReviewActions {

  public static final String APPROVED = "approved";
  public static final String DENIED = "denied";
  public static final String PENDED = "pended";

  private ReviewActions() {}

  public static Stream<String> codes(AdjudicationComponent adjudication) {
    Extension action = adjudication.getExtensionByUrl(REVIEW_ACTION);
    Extension code = action == null ? null : action.getExtensionByUrl(REVIEW_ACTION_CODE);
    return code != null && code.getValue() instanceof CodeableConcept concept
        ? concept.getCoding().stream()
            .filter(
                coding -> X12_REVIEW_ACTION_SYSTEM.equals(coding.getSystem()) && coding.hasCode())
            .map(Coding::getCode)
        : Stream.empty();
  }

  public static String decision(ClaimResponse response) {
    if (response == null || response.getStatus() != ClaimResponse.ClaimResponseStatus.ACTIVE) {
      return null;
    }
    Set<String> codes =
        Stream.of(
                response.getAdjudication().stream(),
                response.getItem().stream().flatMap(item -> item.getAdjudication().stream()),
                response.getAddItem().stream().flatMap(item -> item.getAdjudication().stream()))
            .flatMap(Function.identity())
            .flatMap(ReviewActions::codes)
            .collect(Collectors.toSet());
    if (codes.contains("A4")) {
      return PENDED;
    }
    if (response.getOutcome() != ClaimResponse.RemittanceOutcome.COMPLETE) {
      return null;
    }
    if (codes.contains("A3")) {
      return DENIED;
    }
    return codes.contains("A1") ? APPROVED : null;
  }
}
