package io.github.samarthshubham.clinic.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import ca.uhn.fhir.context.FhirContext;
import io.github.samarthshubham.clinic.support.GoldenFhir;
import java.time.LocalDate;
import java.util.List;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.ExplanationOfBenefit;
import org.junit.jupiter.api.Test;

class InsuranceMapperTest {
  private static final LocalDate TODAY = LocalDate.of(2026, 12, 3);
  private static final FhirContext FHIR = FhirContext.forR4Cached();

  private final InsuranceMapper mapper = new InsuranceMapper(new CoverageMapper());

  @Test
  void mapsPdexReviewActionAndCarinClaimsSeparately() {
    var authorization = benefit("prior-authorization-eob");
    var claim = benefit("professional-claim-eob");

    var summary = mapper.toResponse(List.of(), List.of(claim, authorization), TODAY);

    assertThat(summary.claims())
        .singleElement()
        .satisfies(
            item -> {
              assertThat(item.status()).isEqualTo("partial");
              assertThat(item.billed()).isNotNull();
            });
    assertThat(summary.priorAuthorizations())
        .singleElement()
        .satisfies(
            item -> {
              assertThat(item.status()).isEqualTo("approved");
              assertThat(item.services()).containsExactly("Polysomnography");
            });
  }

  @Test
  void choosesCurrentCoverageAndOnlyCallsCoverageActiveInsideItsPeriod() {
    var active = coverage("2026-01-01", "2026-12-31", "active");
    var future = coverage("2027-01-01", "2027-12-31", "active");
    var cancelled = coverage("2026-05-01", "2026-06-30", "cancelled");

    assertThat(
            mapper
                .toResponse(List.of(future, cancelled, active), List.of(), TODAY)
                .coverage()
                .periodStart())
        .isEqualTo(LocalDate.of(2026, 1, 1));
    assertThat(mapper.toResponse(List.of(future, cancelled), List.of(), TODAY).coverage().status())
        .isEqualTo("inactive");
    assertThat(mapper.toResponse(List.of(cancelled), List.of(), TODAY).coverage().status())
        .isEqualTo("cancelled");
  }

  @Test
  void distinguishesMixedDecisionsAndExcludesBenefitsEnteredInError() {
    var authorization = benefit("prior-authorization-eob");
    var second = authorization.getItemFirstRep().copy().setSequence(2);
    second
        .getAdjudicationFirstRep()
        .getExtension()
        .getFirst()
        .getExtension()
        .get(1)
        .setValue(
            new org.hl7.fhir.r4.model.CodeableConcept()
                .addCoding(
                    new Coding("https://codesystem.x12.org/005010/306", "A3", "Not Certified")));
    authorization.addItem(second);
    var erroneous =
        benefit("professional-claim-eob")
            .setStatus(ExplanationOfBenefit.ExplanationOfBenefitStatus.ENTEREDINERROR);

    var summary = mapper.toResponse(List.of(), List.of(authorization, erroneous), TODAY);

    assertThat(summary.priorAuthorizations())
        .singleElement()
        .satisfies(item -> assertThat(item.status()).isEqualTo("mixed"));
    assertThat(summary.claims()).isEmpty();
  }

  private static ExplanationOfBenefit benefit(String fixture) {
    return FHIR.newJsonParser()
        .parseResource(ExplanationOfBenefit.class, GoldenFhir.read("pdex/" + fixture + ".json"));
  }

  private static Coverage coverage(String start, String end, String status) {
    var coverage = new Coverage().setStatus(Coverage.CoverageStatus.fromCode(status));
    coverage
        .getPeriod()
        .setStartElement(new DateTimeType(start))
        .setEndElement(new DateTimeType(end));
    return coverage;
  }
}
