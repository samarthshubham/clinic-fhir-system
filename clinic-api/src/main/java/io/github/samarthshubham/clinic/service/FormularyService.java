package io.github.samarthshubham.clinic.service;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.DataFormatException;
import io.github.samarthshubham.clinic.config.PayerApiProperties;
import io.github.samarthshubham.clinic.dto.FormularyResponse;
import io.github.samarthshubham.clinic.exception.FormularyUnavailableException;
import io.github.samarthshubham.clinic.mapper.FormularyMapper;
import java.net.URI;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.hl7.fhir.r4.model.Basic;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Enumerations.PublicationStatus;
import org.hl7.fhir.r4.model.InsurancePlan;
import org.hl7.fhir.r4.model.MedicationKnowledge;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriBuilder;

@Service
public class FormularyService {

  private static final String PROFILE =
      "http://hl7.org/fhir/us/davinci-drug-formulary/StructureDefinition/usdf-";
  private static final MediaType FHIR_JSON = MediaType.parseMediaType("application/fhir+json");
  private static final String FHIR_ID = "[A-Za-z0-9.-]{1,64}";

  private final CoverageService coverages;
  private final PayerApiProperties payer;
  private final RestClient client;
  private final FhirContext context;
  private final Clock clock;

  @Autowired
  public FormularyService(
      CoverageService coverages, PayerApiProperties payer, RestClient client, FhirContext context) {
    this(coverages, payer, client, context, Clock.systemDefaultZone());
  }

  FormularyService(
      CoverageService coverages,
      PayerApiProperties payer,
      RestClient client,
      FhirContext context,
      Clock clock) {
    this.coverages = coverages;
    this.payer = payer;
    this.client = client;
    this.context = context;
    this.clock = clock;
  }

  public FormularyResponse search(String patientId, String drugName) {
    var coverage = coverages.findActiveCoverage(patientId);
    LocalDate today = LocalDate.now(clock);
    if (coverage == null
        || !payer.payerId().equals(coverage.payerId())
        || coverage.planName() == null
        || coverage.planName().isBlank()
        || (coverage.periodStart() != null && coverage.periodStart().isAfter(today))
        || (coverage.periodEnd() != null && coverage.periodEnd().isBefore(today))) {
      return new FormularyResponse(null, List.of());
    }

    String planName = coverage.planName();
    Bundle plans =
        search(
            uri ->
                uri.path("/fhir/InsurancePlan")
                    .queryParam("name:exact", "{plan}")
                    .queryParam("_include", "InsurancePlan:formulary-coverage")
                    .build(Map.of("plan", escape(planName))));
    List<InsurancePlan> matchingPlans =
        resources(plans, InsurancePlan.class).stream()
            .filter(plan -> plan.getMeta().hasProfile(PROFILE + "PayerInsurancePlan"))
            .filter(plan -> planName.equals(plan.getName()) && active(plan, today))
            .toList();
    if (matchingPlans.size() != 1 || plans.getLink(Bundle.LINK_NEXT) != null) {
      return new FormularyResponse(null, List.of());
    }

    List<String> references = FormularyMapper.references(matchingPlans.getFirst());
    List<String> formularyIds =
        resources(plans, InsurancePlan.class).stream()
            .filter(plan -> plan.getMeta().hasProfile(PROFILE + "Formulary"))
            .filter(plan -> active(plan, today))
            .map(plan -> plan.getIdElement().getIdPart())
            .filter(id -> id != null && id.matches(FHIR_ID) && references.contains(id))
            .distinct()
            .toList();
    if (formularyIds.isEmpty()) {
      return new FormularyResponse(null, List.of());
    }

    return new FormularyResponse(
        planName,
        formularyIds.stream()
            .flatMap(id -> drugs(id, drugName, today).stream())
            .distinct()
            .toList());
  }

  private List<FormularyResponse.Drug> drugs(String formularyId, String name, LocalDate today) {
    Bundle items =
        search(
            uri ->
                uri.path("/fhir/Basic")
                    .queryParam("formulary", "{formulary}")
                    .queryParam("status", "active")
                    .queryParam("subject:MedicationKnowledge.drug-name", "{drug}")
                    .queryParam("_include", "Basic:subject")
                    .queryParam("_count", 25)
                    .build(
                        Map.of("formulary", "InsurancePlan/" + formularyId, "drug", escape(name))));
    Map<String, MedicationKnowledge> knowledge = new HashMap<>();
    for (MedicationKnowledge drug : resources(items, MedicationKnowledge.class)) {
      if (drug.getMeta().hasProfile(PROFILE + "FormularyDrug")
          && drug.getStatus() == MedicationKnowledge.MedicationKnowledgeStatus.ACTIVE) {
        knowledge.put(drug.getIdElement().getIdPart(), drug);
      }
    }
    return resources(items, Basic.class).stream()
        .filter(item -> item.getMeta().hasProfile(PROFILE + "FormularyItem"))
        .filter(item -> FormularyMapper.isCurrentItem(item, formularyId, today))
        .filter(
            item ->
                "MedicationKnowledge"
                    .equals(item.getSubject().getReferenceElement().getResourceType()))
        .map(
            item -> {
              MedicationKnowledge drug =
                  knowledge.get(item.getSubject().getReferenceElement().getIdPart());
              return drug == null ? null : FormularyMapper.drug(item, drug);
            })
        .filter(Objects::nonNull)
        .toList();
  }

  private Bundle search(Function<UriBuilder, URI> uri) {
    try {
      String body = client.get().uri(uri).accept(FHIR_JSON).retrieve().body(String.class);
      if (body == null || body.isBlank()) {
        throw new FormularyUnavailableException();
      }
      Bundle result = context.newJsonParser().parseResource(Bundle.class, body);
      if (result.getType() != Bundle.BundleType.SEARCHSET) {
        throw new FormularyUnavailableException();
      }
      return result;
    } catch (RestClientException | DataFormatException e) {
      throw new FormularyUnavailableException();
    }
  }

  private static boolean active(InsurancePlan plan, LocalDate today) {
    return plan.getStatus() == PublicationStatus.ACTIVE
        && FormularyMapper.includesDate(plan.getPeriod(), today);
  }

  private static <T extends Resource> List<T> resources(Bundle bundle, Class<T> type) {
    return bundle.getEntry().stream()
        .map(Bundle.BundleEntryComponent::getResource)
        .filter(type::isInstance)
        .map(type::cast)
        .toList();
  }

  private static String escape(String value) {
    return value.replace("\\", "\\\\").replace(",", "\\,").replace("|", "\\|").replace("$", "\\$");
  }
}
