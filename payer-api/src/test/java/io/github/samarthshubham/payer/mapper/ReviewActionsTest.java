package io.github.samarthshubham.payer.mapper;

import static io.github.samarthshubham.payer.service.ClaimSubmitService.REVIEW_ACTION;
import static io.github.samarthshubham.payer.service.ClaimSubmitService.REVIEW_ACTION_CODE;
import static io.github.samarthshubham.payer.service.ClaimSubmitService.X12_REVIEW_ACTION_SYSTEM;
import static org.assertj.core.api.Assertions.assertThat;

import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ReviewActionsTest {

  @ParameterizedTest
  @CsvSource(
      value = {
        "A1, approved",
        "A3, denied",
        "A4, pended",
        "NA, NULL",
        "A2, NULL",
        "A1 A1, approved",
        "A1 A4, pended",
        "A3 A4, pended",
        "A1 A3, denied",
        "A1 NA, approved"
      },
      nullValues = "NULL")
  void readsTheDecisionFromTheReviewActions(String codes, String expected) {
    assertThat(ReviewActions.decision(response(codes.split(" ")))).isEqualTo(expected);
  }

  @Test
  void aResponseThatIsNotActiveHasNoDecision() {
    ClaimResponse cancelled = response("A1").setStatus(ClaimResponse.ClaimResponseStatus.CANCELLED);

    assertThat(ReviewActions.decision(cancelled)).isNull();
  }

  @Test
  void anUnfinishedResponseHasNoFinalDecision() {
    ClaimResponse queued = response("A1").setOutcome(ClaimResponse.RemittanceOutcome.QUEUED);

    assertThat(ReviewActions.decision(queued)).isNull();
  }

  @Test
  void noResponseOrNoReviewActionHasNoDecision() {
    assertThat(ReviewActions.decision(null)).isNull();
    assertThat(ReviewActions.decision(response())).isNull();
  }

  private static ClaimResponse response(String... codes) {
    ClaimResponse response =
        new ClaimResponse()
            .setStatus(ClaimResponse.ClaimResponseStatus.ACTIVE)
            .setOutcome(ClaimResponse.RemittanceOutcome.COMPLETE);
    for (int index = 0; index < codes.length; index++) {
      response
          .addItem()
          .setItemSequence(index + 1)
          .addAdjudication()
          .addExtension()
          .setUrl(REVIEW_ACTION)
          .addExtension(
              REVIEW_ACTION_CODE,
              new CodeableConcept(new Coding(X12_REVIEW_ACTION_SYSTEM, codes[index], null)));
    }
    return response;
  }
}
