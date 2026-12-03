package io.github.samarthshubham.clinic.mapper;

import io.github.samarthshubham.clinic.dto.InsuranceResponse;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.ExplanationOfBenefit;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.Money;
import org.springframework.stereotype.Component;

@Component
public class InsuranceMapper {
  private static final String PDEX = "http://hl7.org/fhir/us/davinci-pdex/StructureDefinition/";
  private static final String REVIEW_ACTION = PDEX + "extension-reviewAction";
  private static final String REVIEW_CODE = PDEX + "extension-reviewActionCode";
  private static final String X12_REVIEW = "https://codesystem.x12.org/005010/306";
  private static final String CLAIM_ADJUDICATION =
      "http://terminology.hl7.org/CodeSystem/adjudication";
  private static final String ABSENT_REASON =
      "http://terminology.hl7.org/CodeSystem/data-absent-reason";
  private static final Comparator<LocalDate> NEWEST =
      Comparator.nullsLast(Comparator.reverseOrder());

  private final CoverageMapper coverageMapper;

  public InsuranceMapper(CoverageMapper coverageMapper) {
    this.coverageMapper = coverageMapper;
  }

  public InsuranceResponse toResponse(
      List<Coverage> coverages, List<ExplanationOfBenefit> benefits, LocalDate today) {
    var coverage =
        coverages.stream()
            .filter(c -> c.getStatus() != Coverage.CoverageStatus.ENTEREDINERROR)
            .map(coverageMapper::toResponse)
            .min(
                Comparator.comparing(
                        (io.github.samarthshubham.clinic.dto.CoverageResponse c) ->
                            !effective(c.status(), c.periodStart(), c.periodEnd(), today))
                    .thenComparing(
                        io.github.samarthshubham.clinic.dto.CoverageResponse::periodStart, NEWEST))
            .map(
                c ->
                    new InsuranceResponse.Coverage(
                        c.payerName(),
                        c.planName(),
                        c.memberId(),
                        effective(c.status(), c.periodStart(), c.periodEnd(), today)
                            ? "active"
                            : "active".equals(c.status()) ? "inactive" : c.status(),
                        c.periodStart(),
                        c.periodEnd()))
            .orElse(null);
    var visibleBenefits =
        benefits.stream()
            .filter(
                eob ->
                    eob.getStatus()
                        != ExplanationOfBenefit.ExplanationOfBenefitStatus.ENTEREDINERROR)
            .sorted(
                Comparator.comparing(eob -> FhirValues.localDate(eob.getCreatedElement()), NEWEST))
            .toList();
    var priorAuthorizations =
        visibleBenefits.stream()
            .filter(eob -> eob.getUse() == ExplanationOfBenefit.Use.PREAUTHORIZATION)
            .map(InsuranceMapper::priorAuthorization)
            .toList();
    var claims =
        visibleBenefits.stream()
            .filter(eob -> eob.getUse() == ExplanationOfBenefit.Use.CLAIM)
            .map(InsuranceMapper::claim)
            .toList();
    return new InsuranceResponse(coverage, priorAuthorizations, claims);
  }

  private static boolean effective(String status, LocalDate start, LocalDate end, LocalDate today) {
    return "active".equals(status)
        && (start == null || !today.isBefore(start))
        && (end == null || !today.isAfter(end));
  }

  private static InsuranceResponse.PriorAuthorization priorAuthorization(ExplanationOfBenefit eob) {
    return new InsuranceResponse.PriorAuthorization(
        FhirValues.idOf(eob),
        eob.getPreAuthRef().stream()
            .filter(ref -> ref.hasValue())
            .map(ref -> ref.getValue())
            .findFirst()
            .orElse(null),
        services(eob),
        priorAuthorizationStatus(eob),
        FhirValues.localDate(eob.getCreatedElement()));
  }

  private static String priorAuthorizationStatus(ExplanationOfBenefit eob) {
    if (eob.getStatus() == ExplanationOfBenefit.ExplanationOfBenefitStatus.CANCELLED) {
      return "cancelled";
    }
    var decisions =
        eob.getItem().stream()
            .flatMap(item -> item.getAdjudication().stream())
            .flatMap(adjudication -> adjudication.getExtensionsByUrl(REVIEW_ACTION).stream())
            .flatMap(review -> review.getExtensionsByUrl(REVIEW_CODE).stream())
            .map(Extension::getValue)
            .filter(CodeableConcept.class::isInstance)
            .map(CodeableConcept.class::cast)
            .flatMap(code -> code.getCoding().stream())
            .filter(coding -> X12_REVIEW.equals(coding.getSystem()))
            .map(Coding::getCode)
            .filter(Objects::nonNull)
            .map(
                code ->
                    switch (code) {
                      case "A1" -> "approved";
                      case "A2" -> "partially-approved";
                      case "A3" -> "denied";
                      case "A4" -> "pending";
                      case "NA" -> "not-required";
                      default -> "unknown";
                    })
            .distinct()
            .toList();
    if (decisions.size() > 1) {
      return "mixed";
    }
    if (!decisions.isEmpty()) {
      return decisions.getFirst();
    }
    return eob.getOutcome() == ExplanationOfBenefit.RemittanceOutcome.QUEUED
        ? "pending"
        : "unknown";
  }

  private static InsuranceResponse.Claim claim(ExplanationOfBenefit eob) {
    var billed =
        eob.getTotal().stream()
            .filter(total -> total.getCategory().hasCoding(CLAIM_ADJUDICATION, "submitted"))
            .map(total -> amount(total.getAmount()))
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);
    return new InsuranceResponse.Claim(
        FhirValues.idOf(eob),
        services(eob),
        FhirValues.localDate(eob.getBillablePeriod().getStartElement()),
        eob.getStatus() == ExplanationOfBenefit.ExplanationOfBenefitStatus.CANCELLED
            ? "cancelled"
            : eob.hasOutcome() ? eob.getOutcome().toCode() : "unknown",
        billed,
        amount(eob.getPayment().getAmount()));
  }

  private static InsuranceResponse.Amount amount(Money amount) {
    return amount.hasValue() && amount.hasCurrency()
        ? new InsuranceResponse.Amount(amount.getValue(), amount.getCurrency())
        : null;
  }

  private static List<String> services(ExplanationOfBenefit eob) {
    return Stream.concat(
            eob.getItem().stream().map(item -> item.getProductOrService()),
            eob.getAddItem().stream().map(item -> item.getProductOrService()))
        .map(
            service ->
                service.hasText()
                    ? service.getText()
                    : service.getCoding().stream()
                        .filter(Coding::hasDisplay)
                        .filter(coding -> !ABSENT_REASON.equals(coding.getSystem()))
                        .map(Coding::getDisplay)
                        .findFirst()
                        .orElse(null))
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }
}
