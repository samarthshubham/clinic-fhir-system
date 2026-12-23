package io.github.samarthshubham.clinic.service;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.ReferenceClientParam;
import ca.uhn.fhir.rest.gclient.TokenClientParam;
import io.github.samarthshubham.clinic.dto.CoverageRequest;
import io.github.samarthshubham.clinic.dto.CoverageResponse;
import io.github.samarthshubham.clinic.dto.PageResponse;
import io.github.samarthshubham.clinic.exception.ReferenceValidationException;
import io.github.samarthshubham.clinic.exception.ResourceNotFoundException;
import io.github.samarthshubham.clinic.mapper.CoverageMapper;
import io.github.samarthshubham.clinic.mapper.PageMapper;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.Identifier;
import org.springframework.stereotype.Service;

@Service
public class CoverageService {

  private static final int PATIENTS_PER_SEARCH = 100;
  private static final int SEARCH_PAGE_SIZE = 200;

  private final IGenericClient fhirClient;
  private final CoverageMapper coverageMapper;

  public CoverageService(IGenericClient fhirClient, CoverageMapper coverageMapper) {
    this.fhirClient = fhirClient;
    this.coverageMapper = coverageMapper;
  }

  public CoverageResponse createCoverage(CoverageRequest request) {
    String payerOrganizationId = findOrCreatePayer(request);
    var outcome =
        fhirClient.create().resource(coverageMapper.toFhir(request, payerOrganizationId)).execute();
    String id = outcome.getId().getIdPart();
    return coverageMapper.toResponse(
        fhirClient.read().resource(Coverage.class).withId(id).execute());
  }

  public CoverageResponse getCoverage(String id) {
    return coverageMapper.toResponse(findCoverage(id));
  }

  public CoverageResponse updateCoverage(String id, CoverageRequest request) {
    if (!request.patientId().equals(getCoverage(id).patientId())) {
      throw new ReferenceValidationException("Coverage", id, request.patientId());
    }
    Coverage coverage = coverageMapper.toFhir(request, findOrCreatePayer(request));
    coverage.setId(id);
    fhirClient.update().resource(coverage).execute();
    return coverageMapper.toResponse(findCoverage(id));
  }

  public PageResponse<CoverageResponse> getCoveragesForPatient(String patientId) {
    return PageMapper.toPage(
        fhirClient
            .search()
            .forResource(Coverage.class)
            .where(new ReferenceClientParam("beneficiary").hasId("Patient/" + patientId))
            .returnBundle(Bundle.class)
            .execute(),
        Coverage.class,
        coverageMapper::toResponse);
  }

  public Optional<String> memberIdForPayer(String patientId, String payerId) {
    Bundle bundle =
        fhirClient
            .search()
            .forResource(Coverage.class)
            .where(new ReferenceClientParam("beneficiary").hasId("Patient/" + patientId))
            .count(100)
            .returnBundle(Bundle.class)
            .execute();
    if (bundle.getLink(Bundle.LINK_NEXT) != null) {
      return Optional.empty();
    }
    var memberIds =
        bundle.getEntry().stream()
            .map(Bundle.BundleEntryComponent::getResource)
            .filter(Coverage.class::isInstance)
            .map(Coverage.class::cast)
            .filter(coverage -> coverage.getStatus() != Coverage.CoverageStatus.ENTEREDINERROR)
            .filter(
                coverage ->
                    "Patient"
                        .equals(coverage.getBeneficiary().getReferenceElement().getResourceType()))
            .filter(
                coverage ->
                    patientId.equals(coverage.getBeneficiary().getReferenceElement().getIdPart()))
            .filter(coverage -> CoverageMapper.isForPayer(coverage, payerId))
            .flatMap(coverage -> coverage.getIdentifier().stream())
            .filter(identifier -> CoverageMapper.MEMBER_ID_SYSTEM.equals(identifier.getSystem()))
            .filter(Identifier::hasValue)
            .map(Identifier::getValue)
            .distinct()
            .toList();
    return memberIds.size() == 1 ? Optional.of(memberIds.getFirst()) : Optional.empty();
  }

  public Set<String> patientsWithActiveCoverage(List<String> patientIds) {
    Set<String> covered = new HashSet<>();
    for (int from = 0; from < patientIds.size(); from += PATIENTS_PER_SEARCH) {
      List<String> batch =
          patientIds.subList(from, Math.min(from + PATIENTS_PER_SEARCH, patientIds.size()));
      Bundle first =
          fhirClient
              .search()
              .forResource(Coverage.class)
              .where(
                  new ReferenceClientParam("beneficiary")
                      .hasAnyOfIds(batch.stream().map(id -> "Patient/" + id).toList()))
              .and(new TokenClientParam("status").exactly().code("active"))
              .count(SEARCH_PAGE_SIZE)
              .returnBundle(Bundle.class)
              .execute();
      FhirPages.resources(fhirClient, first, Coverage.class)
          .forEach(
              coverage -> covered.add(coverage.getBeneficiary().getReferenceElement().getIdPart()));
    }
    return covered;
  }

  public CoverageResponse findActiveCoverage(String patientId) {
    Coverage coverage = findActiveCoverageResource(patientId);
    return coverage == null ? null : coverageMapper.toResponse(coverage);
  }

  public Coverage findActiveCoverageResource(String patientId) {
    Bundle bundle =
        fhirClient
            .search()
            .forResource(Coverage.class)
            .where(new ReferenceClientParam("beneficiary").hasId("Patient/" + patientId))
            .and(new TokenClientParam("status").exactly().code("active"))
            .sort()
            .descending("_lastUpdated")
            .count(1)
            .returnBundle(Bundle.class)
            .execute();
    return bundle.getEntry().stream()
        .map(Bundle.BundleEntryComponent::getResource)
        .filter(Coverage.class::isInstance)
        .map(Coverage.class::cast)
        .findFirst()
        .orElse(null);
  }

  private Coverage findCoverage(String id) {
    try {
      return fhirClient.read().resource(Coverage.class).withId(id).execute();
    } catch (ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException e) {
      throw new ResourceNotFoundException("Coverage", id);
    }
  }

  private String findOrCreatePayer(CoverageRequest request) {
    return fhirClient
        .create()
        .resource(coverageMapper.toPayerOrganization(request))
        .conditionalByUrl(
            "Organization?identifier=" + CoverageMapper.PAYER_SYSTEM + "|" + request.payerId())
        .execute()
        .getId()
        .getIdPart();
  }
}
