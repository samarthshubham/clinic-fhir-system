package io.github.samarthshubham.clinic.service;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.DateClientParam;
import ca.uhn.fhir.rest.gclient.ReferenceClientParam;
import ca.uhn.fhir.rest.gclient.StringClientParam;
import ca.uhn.fhir.rest.gclient.TokenClientParam;
import io.github.samarthshubham.clinic.dto.PageResponse;
import io.github.samarthshubham.clinic.dto.PatientRequest;
import io.github.samarthshubham.clinic.dto.PatientResponse;
import io.github.samarthshubham.clinic.exception.ResourceNotFoundException;
import io.github.samarthshubham.clinic.mapper.EncounterMapper;
import io.github.samarthshubham.clinic.mapper.PageMapper;
import io.github.samarthshubham.clinic.mapper.PatientMapper;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Patient;
import org.springframework.stereotype.Service;

@Service
public class PatientService {

  private static final SecureRandom MRN_RANDOM = new SecureRandom();
  private static final int MRN_ATTEMPTS = 5;
  private static final int ENCOUNTER_PAGE_SIZE = 200;

  private final IGenericClient fhirClient;
  private final PatientMapper patientMapper;

  public PatientService(IGenericClient fhirClient, PatientMapper patientMapper) {
    this.fhirClient = fhirClient;
    this.patientMapper = patientMapper;
  }

  public PatientResponse createPatient(PatientRequest request) {
    var outcome = fhirClient.create().resource(patientMapper.toFhir(withMrn(request))).execute();
    String id = outcome.getId().getIdPart();
    return patientMapper.toResponse(fhirClient.read().resource(Patient.class).withId(id).execute());
  }

  static String newMrn() {
    return "PX-%08d".formatted(MRN_RANDOM.nextInt(100_000_000));
  }

  private String unusedMrn() {
    for (int attempt = 0; attempt < MRN_ATTEMPTS; attempt++) {
      String mrn = newMrn();
      Bundle existing =
          fhirClient
              .search()
              .forResource(Patient.class)
              .where(
                  new TokenClientParam("identifier")
                      .exactly()
                      .systemAndCode(PatientMapper.MRN_SYSTEM, mrn))
              .returnBundle(Bundle.class)
              .execute();
      if (!existing.hasEntry()) {
        return mrn;
      }
    }
    throw new IllegalStateException("No unused MRN after " + MRN_ATTEMPTS + " attempts");
  }

  private PatientRequest withMrn(PatientRequest request) {
    if (request.mrn() != null && !request.mrn().isBlank()) {
      return request;
    }
    return new PatientRequest(
        request.firstName(),
        request.lastName(),
        request.dateOfBirth(),
        request.gender(),
        request.phone(),
        request.email(),
        unusedMrn());
  }

  public PatientResponse getPatient(String id) {
    return patientMapper.toResponse(findPatient(id));
  }

  public Patient findPatient(String id) {
    try {
      return fhirClient.read().resource(Patient.class).withId(id).execute();
    } catch (ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException e) {
      throw new ResourceNotFoundException("Patient", id);
    }
  }

  public PageResponse<PatientResponse> searchPatients(
      String name, LocalDate dob, boolean includeLastEncounter) {
    var query = fhirClient.search().forResource(Patient.class).returnBundle(Bundle.class);
    if (name != null && !name.isBlank()) {
      query = query.where(new StringClientParam("name").matches().value(name));
    }
    if (dob != null) {
      query = query.where(new DateClientParam("birthdate").exactly().day(dob.toString()));
    }
    Bundle patients = query.execute();
    Map<String, LocalDate> lastEncounters =
        includeLastEncounter ? lastEncounterDates(patients) : Map.of();
    return PageMapper.toPage(
        patients,
        Patient.class,
        patient ->
            patientMapper.toResponse(
                patient, lastEncounters.get(patient.getIdElement().getIdPart())));
  }

  private Map<String, LocalDate> lastEncounterDates(Bundle patients) {
    List<String> ids =
        patients.getEntry().stream()
            .map(Bundle.BundleEntryComponent::getResource)
            .filter(Patient.class::isInstance)
            .map(patient -> patient.getIdElement().getIdPart())
            .toList();
    Map<String, LocalDate> dates = new HashMap<>();
    if (ids.isEmpty()) {
      return dates;
    }
    Bundle page =
        fhirClient
            .search()
            .forResource(Encounter.class)
            .where(
                new ReferenceClientParam("subject")
                    .hasAnyOfIds(ids.stream().map(id -> "Patient/" + id).toList()))
            .sort()
            .descending("date")
            .elementsSubset("subject", "period")
            .count(ENCOUNTER_PAGE_SIZE)
            .returnBundle(Bundle.class)
            .execute();
    while (true) {
      for (var entry : page.getEntry()) {
        if (entry.getResource() instanceof Encounter encounter) {
          LocalDate start = EncounterMapper.startDate(encounter);
          if (start != null) {
            dates.putIfAbsent(EncounterMapper.subjectPatientId(encounter), start);
          }
        }
      }
      if (dates.size() == ids.size() || page.getLink(Bundle.LINK_NEXT) == null) {
        return dates;
      }
      page = fhirClient.loadPage().next(page).execute();
    }
  }
}
