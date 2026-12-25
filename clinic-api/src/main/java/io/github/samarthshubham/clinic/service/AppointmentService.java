package io.github.samarthshubham.clinic.service;

import ca.uhn.fhir.model.api.Include;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.DateClientParam;
import ca.uhn.fhir.rest.gclient.ReferenceClientParam;
import io.github.samarthshubham.clinic.dto.AppointmentRequest;
import io.github.samarthshubham.clinic.dto.AppointmentResponse;
import io.github.samarthshubham.clinic.dto.PageResponse;
import io.github.samarthshubham.clinic.dto.PatientResponse;
import io.github.samarthshubham.clinic.dto.ScheduledAppointment;
import io.github.samarthshubham.clinic.exception.InvalidDateRangeException;
import io.github.samarthshubham.clinic.exception.ResourceNotFoundException;
import io.github.samarthshubham.clinic.exception.StatusTransitionException;
import io.github.samarthshubham.clinic.mapper.AppointmentMapper;
import io.github.samarthshubham.clinic.mapper.PageMapper;
import io.github.samarthshubham.clinic.mapper.PatientMapper;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.Appointment;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class AppointmentService {

  private static final int SEARCH_PAGE_SIZE = 200;
  private static final int MAX_SCHEDULE_DAYS = 31;
  private static final Map<String, Set<String>> TRANSITIONS =
      Map.of(
          "booked", Set.of("arrived", "noshow", "cancelled"),
          "arrived", Set.of("fulfilled"));

  private final IGenericClient fhirClient;
  private final AppointmentMapper appointmentMapper;
  private final CrdService crdService;
  private final CoverageService coverageService;
  private final PatientMapper patientMapper;
  private final ZoneId clinicZone;

  @Autowired
  public AppointmentService(
      IGenericClient fhirClient,
      AppointmentMapper appointmentMapper,
      CrdService crdService,
      CoverageService coverageService,
      PatientMapper patientMapper) {
    this(
        fhirClient,
        appointmentMapper,
        crdService,
        coverageService,
        patientMapper,
        ZoneId.systemDefault());
  }

  AppointmentService(
      IGenericClient fhirClient,
      AppointmentMapper appointmentMapper,
      CrdService crdService,
      CoverageService coverageService,
      PatientMapper patientMapper,
      ZoneId clinicZone) {
    this.fhirClient = fhirClient;
    this.appointmentMapper = appointmentMapper;
    this.crdService = crdService;
    this.coverageService = coverageService;
    this.patientMapper = patientMapper;
    this.clinicZone = clinicZone;
  }

  public PageResponse<ScheduledAppointment> getSchedule(
      LocalDate from, LocalDate to, String practitionerId) {
    if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= MAX_SCHEDULE_DAYS) {
      throw new InvalidDateRangeException(MAX_SCHEDULE_DAYS);
    }
    var query =
        fhirClient
            .search()
            .forResource(Appointment.class)
            .where(new DateClientParam("date").afterOrEquals().second(startOfDay(from)))
            .and(new DateClientParam("date").before().second(startOfDay(to.plusDays(1))))
            .include(new Include("Appointment:patient"))
            .count(SEARCH_PAGE_SIZE)
            .returnBundle(Bundle.class);
    if (practitionerId != null) {
      query = query.and(new ReferenceClientParam("actor").hasId("Practitioner/" + practitionerId));
    }
    List<Resource> found = FhirPages.resources(fhirClient, query.execute(), Resource.class);
    Map<String, PatientResponse> patients =
        found.stream()
            .filter(Patient.class::isInstance)
            .map(Patient.class::cast)
            .map(patientMapper::toResponse)
            .collect(Collectors.toMap(PatientResponse::id, Function.identity(), (a, b) -> a));
    List<AppointmentResponse> appointments =
        found.stream()
            .filter(Appointment.class::isInstance)
            .map(Appointment.class::cast)
            .map(appointmentMapper::toResponse)
            .filter(appointment -> appointment.start() != null)
            .sorted(Comparator.comparing(appointment -> appointment.start().toInstant()))
            .toList();
    Set<String> covered =
        coverageService.patientsWithActiveCoverage(
            appointments.stream()
                .map(AppointmentResponse::patientId)
                .filter(Objects::nonNull)
                .distinct()
                .toList());
    List<ScheduledAppointment> items =
        appointments.stream()
            .map(
                appointment ->
                    scheduled(appointment, patients.get(appointment.patientId()), covered))
            .toList();
    return new PageResponse<>(items, items.size());
  }

  public AppointmentResponse changeStatus(String id, String status) {
    Appointment appointment = getAppointment(id);
    String current = appointment.hasStatus() ? appointment.getStatus().toCode() : "unknown";
    if (!TRANSITIONS.getOrDefault(current, Set.of()).contains(status)) {
      throw new StatusTransitionException(current, status);
    }
    appointment.setStatus(Appointment.AppointmentStatus.fromCode(status));
    fhirClient.update().resource(appointment).execute();
    return appointmentMapper.toResponse(getAppointment(id));
  }

  private String startOfDay(LocalDate day) {
    return day.atStartOfDay(clinicZone)
        .toOffsetDateTime()
        .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
  }

  private static ScheduledAppointment scheduled(
      AppointmentResponse appointment, PatientResponse patient, Set<String> covered) {
    return new ScheduledAppointment(
        appointment.id(),
        appointment.patientId(),
        appointment.practitionerId(),
        appointment.start(),
        appointment.end(),
        appointment.description(),
        appointment.status(),
        patient == null ? null : fullName(patient),
        patient == null ? null : patient.mrn(),
        covered.contains(appointment.patientId()) ? "active" : null);
  }

  private static String fullName(PatientResponse patient) {
    String name =
        Stream.of(patient.firstName(), patient.lastName())
            .filter(Objects::nonNull)
            .collect(Collectors.joining(" "));
    return name.isEmpty() ? null : name;
  }

  public AppointmentResponse createAppointment(
      AppointmentRequest request, String bookingPractitionerId) {
    Appointment appointment = appointmentMapper.toFhir(request);
    appointment
        .getExtension()
        .addAll(
            crdService
                .checkAppointment(
                    appointment,
                    request.patientId(),
                    request.practitionerId(),
                    bookingPractitionerId)
                .coverageInformation());
    var outcome = fhirClient.create().resource(appointment).execute();
    String id = outcome.getId().getIdPart();
    return appointmentMapper.toResponse(
        fhirClient.read().resource(Appointment.class).withId(id).execute());
  }

  public Appointment getAppointment(String id) {
    try {
      return fhirClient.read().resource(Appointment.class).withId(id).execute();
    } catch (ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException e) {
      throw new ResourceNotFoundException("Appointment", id);
    }
  }

  public PageResponse<AppointmentResponse> getAppointmentsForPatient(String patientId) {
    Bundle bundle =
        fhirClient
            .search()
            .forResource(Appointment.class)
            .where(new ReferenceClientParam("actor").hasId("Patient/" + patientId))
            .returnBundle(Bundle.class)
            .execute();
    return PageMapper.toPage(bundle, Appointment.class, appointmentMapper::toResponse);
  }

  public Bundle getUpcomingAppointmentsForPatient(String patientId) {
    return fhirClient
        .search()
        .forResource(Appointment.class)
        .where(new ReferenceClientParam("actor").hasId("Patient/" + patientId))
        .and(new DateClientParam("date").afterOrEquals().day(LocalDate.now().toString()))
        .sort()
        .ascending("date")
        .count(1)
        .returnBundle(Bundle.class)
        .execute();
  }
}
