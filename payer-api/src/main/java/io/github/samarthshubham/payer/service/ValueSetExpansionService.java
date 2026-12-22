package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.model.api.TemporalPrecisionEnum;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import java.time.Clock;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.UriType;
import org.hl7.fhir.r4.model.ValueSet;
import org.hl7.fhir.r4.model.ValueSet.ValueSetExpansionComponent;
import org.hl7.fhir.r4.model.ValueSet.ValueSetExpansionContainsComponent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class ValueSetExpansionService {

  private static final Logger log = LoggerFactory.getLogger(ValueSetExpansionService.class);

  private final IGenericClient fhirClient;
  private final CanonicalResources canonicalResources;
  private final Clock clock;

  public ValueSetExpansionService(
      IGenericClient fhirClient, CanonicalResources canonicalResources, Clock clock) {
    this.fhirClient = fhirClient;
    this.canonicalResources = canonicalResources;
    this.clock = clock;
  }

  /** Active codes of a ValueSet as of now (DTR oper-5), narrowed to a display text filter. */
  public ValueSet expand(String canonical, String filter) {
    ValueSet valueSet =
        canonicalResources
            .find(ValueSet.class, canonical)
            .orElseThrow(() -> unknownValueSet(canonical));
    boolean enumerated = enumeratesItsCodes(valueSet);
    ValueSet expanded =
        enumerated ? withCurrentExpansion(valueSet) : expandOnPayerHapi(valueSet, filter);
    ValueSetExpansionComponent expansion = expanded.getExpansion();
    if (enumerated && filter != null) {
      expansion.getContains().removeIf(concept -> !matches(concept, filter));
      expansion.setTotal(expansion.getContains().size());
    }
    int inactive = removeInactive(expansion.getContains());
    if (expansion.hasTotal()) {
      expansion.setTotal(expansion.getTotal() - inactive);
    }
    if (filter != null) {
      expansion.addParameter().setName("filter").setValue(new StringType(filter));
    }
    expansion.setTimestampElement(now());
    return expanded;
  }

  ValueSet withCurrentExpansion(ValueSet valueSet) {
    if (!enumeratesItsCodes(valueSet)) {
      return valueSet;
    }
    ValueSet expanded = valueSet.copy();
    ValueSetExpansionComponent expansion = new ValueSetExpansionComponent();
    expansion.setTimestampElement(now());
    for (ValueSet.ConceptSetComponent include : valueSet.getCompose().getInclude()) {
      for (ValueSet.ConceptReferenceComponent concept : include.getConcept()) {
        expansion
            .addContains()
            .setSystem(include.getSystem())
            .setVersion(include.getVersion())
            .setCode(concept.getCode())
            .setDisplay(concept.getDisplay());
      }
    }
    expansion.setTotal(expansion.getContains().size());
    return expanded.setExpansion(expansion);
  }

  private ValueSet expandOnPayerHapi(ValueSet valueSet, String filter) {
    Parameters input = new Parameters();
    input.addParameter().setName("url").setValue(new UriType(valueSet.getUrl()));
    if (valueSet.hasVersion()) {
      input
          .addParameter()
          .setName("valueSetVersion")
          .setValue(new StringType(valueSet.getVersion()));
    }
    if (filter != null) {
      input.addParameter().setName("filter").setValue(new StringType(filter));
    }
    try {
      return fhirClient
          .operation()
          .onType(ValueSet.class)
          .named("$expand")
          .withParameters(input)
          .returnResourceType(ValueSet.class)
          .execute();
    } catch (ResourceNotFoundException | InternalErrorException | UnprocessableEntityException e) {
      log.warn("Payer HAPI could not expand {}", CanonicalResources.canonical(valueSet), e);
      throw new UnprocessableEntityException(
          "Praxis Health Plan cannot expand "
              + CanonicalResources.canonical(valueSet)
              + ", as a code system or ValueSet it draws on is not loaded");
    }
  }

  private DateTimeType now() {
    return new DateTimeType(
        Date.from(clock.instant()), TemporalPrecisionEnum.SECOND, TimeZone.getTimeZone("UTC"));
  }

  private static int removeInactive(List<ValueSetExpansionContainsComponent> concepts) {
    int removed = 0;
    for (ValueSetExpansionContainsComponent concept : List.copyOf(concepts)) {
      removed += removeInactive(concept.getContains());
      if (concept.getInactive()) {
        concepts.remove(concept);
        concepts.addAll(concept.getContains());
        removed++;
      }
    }
    return removed;
  }

  private static boolean matches(ValueSetExpansionContainsComponent concept, String filter) {
    String text = concept.hasDisplay() ? concept.getDisplay() : concept.getCode();
    return text.toLowerCase(Locale.ROOT).contains(filter.toLowerCase(Locale.ROOT));
  }

  private static boolean enumeratesItsCodes(ValueSet valueSet) {
    ValueSet.ValueSetComposeComponent compose = valueSet.getCompose();
    return compose.hasInclude()
        && !compose.hasExclude()
        && compose.getInclude().stream()
            .allMatch(
                include -> include.hasConcept() && !include.hasFilter() && !include.hasValueSet());
  }

  private static ResourceNotFoundException unknownValueSet(String canonical) {
    return new ResourceNotFoundException("Praxis Health Plan has no ValueSet " + canonical);
  }
}
