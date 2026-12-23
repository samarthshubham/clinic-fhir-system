package io.github.samarthshubham.clinic.mapper;

import io.github.samarthshubham.clinic.dto.FormularyResponse.Drug;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import org.hl7.fhir.r4.model.Basic;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.InsurancePlan;
import org.hl7.fhir.r4.model.MedicationKnowledge;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;

public final class FormularyMapper {

  private static final String PROFILE =
      "http://hl7.org/fhir/us/davinci-drug-formulary/StructureDefinition/usdf-";
  private static final String FORMULARY_REFERENCE = extension("FormularyReference");
  private static final String RXNORM = "http://www.nlm.nih.gov/research/umls/rxnorm";

  private FormularyMapper() {}

  public static List<String> references(InsurancePlan plan) {
    return plan.getCoverage().stream()
        .flatMap(coverage -> coverage.getExtensionsByUrl(FORMULARY_REFERENCE).stream())
        .map(Extension::getValue)
        .filter(Reference.class::isInstance)
        .map(Reference.class::cast)
        .map(FormularyMapper::formularyId)
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }

  public static boolean isCurrentItem(Basic item, String formularyId, LocalDate today) {
    Extension status = item.getExtensionByUrl(extension("AvailabilityStatus"));
    return status != null
        && status.getValue() instanceof CodeType code
        && "active".equals(code.getValue())
        && item.getExtensionsByUrl(FORMULARY_REFERENCE).stream()
            .anyMatch(
                ext ->
                    ext.getValue() instanceof Reference ref && formularyId.equals(formularyId(ref)))
        && currentPeriod(item.getExtensionByUrl(extension("AvailabilityPeriod")), today);
  }

  private static boolean currentPeriod(Extension extension, LocalDate today) {
    return extension == null
        || (extension.getValue() instanceof Period period && includesDate(period, today));
  }

  public static boolean includesDate(Period period, LocalDate today) {
    LocalDate start = FhirValues.firstDayCovered(period.getStartElement());
    LocalDate end = FhirValues.lastDayCovered(period.getEndElement());
    return (start == null || !start.isAfter(today)) && (end == null || !end.isBefore(today));
  }

  public static Drug drug(Basic item, MedicationKnowledge knowledge) {
    String name =
        knowledge.getCode().getCoding().stream()
            .filter(coding -> RXNORM.equals(coding.getSystem()) && coding.hasDisplay())
            .map(Coding::getDisplay)
            .findFirst()
            .orElse(knowledge.getCode().getText());
    if (name == null || name.isBlank()) {
      return null;
    }
    List<String> tiers =
        item.getExtensionsByUrl(extension("DrugTierID")).stream()
            .map(Extension::getValue)
            .filter(CodeableConcept.class::isInstance)
            .map(CodeableConcept.class::cast)
            .flatMap(tier -> tier.getCoding().stream())
            .filter(Coding::hasCode)
            .map(tier -> tier.hasDisplay() ? tier.getDisplay() : tier.getCode())
            .distinct()
            .toList();
    Boolean quantityLimit = flag(item, "QuantityLimit");
    List<String> details =
        Boolean.TRUE.equals(quantityLimit)
            ? item.getExtensionsByUrl(extension("QuantityLimitDetail")).stream()
                .flatMap(detail -> detail.getExtensionsByUrl("Description").stream())
                .map(Extension::getValue)
                .filter(StringType.class::isInstance)
                .map(StringType.class::cast)
                .filter(StringType::hasValue)
                .map(StringType::getValue)
                .toList()
            : List.of();
    return new Drug(name, tiers, flag(item, "PriorAuthorization"), quantityLimit, details);
  }

  private static Boolean flag(Basic item, String name) {
    Extension ext = item.getExtensionByUrl(extension(name));
    return ext != null && ext.getValue() instanceof BooleanType flag ? flag.getValue() : null;
  }

  private static String formularyId(Reference ref) {
    return FhirValues.referenceId(ref, "InsurancePlan");
  }

  private static String extension(String name) {
    return PROFILE + name + "-extension";
  }
}
