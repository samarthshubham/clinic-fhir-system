package io.github.samarthshubham.clinic.service;

import static io.github.samarthshubham.clinic.support.FhirClientStub.bundleOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import io.github.samarthshubham.clinic.client.CrdClient;
import io.github.samarthshubham.clinic.client.CrdResult;
import io.github.samarthshubham.clinic.dto.AppointmentRequest;
import io.github.samarthshubham.clinic.dto.AppointmentResponse;
import io.github.samarthshubham.clinic.dto.ScheduledAppointment;
import io.github.samarthshubham.clinic.exception.InvalidDateRangeException;
import io.github.samarthshubham.clinic.exception.ResourceNotFoundException;
import io.github.samarthshubham.clinic.exception.StatusTransitionException;
import io.github.samarthshubham.clinic.mapper.AppointmentMapper;
import io.github.samarthshubham.clinic.mapper.CoverageMapper;
import io.github.samarthshubham.clinic.mapper.PatientMapper;
import io.github.samarthshubham.clinic.support.FhirClientStub;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.hl7.fhir.r4.model.Appointment;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.InstantType;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AppointmentServiceTest {

  private FhirClientStub fhir;
  private AppointmentService service;
  private CrdService crd;

  @BeforeEach
  void setUp() {
    fhir = new FhirClientStub();
    crd = mock(CrdService.class);
    when(crd.checkAppointment(any(), any(), any(), any())).thenReturn(CrdResult.none());
    service =
        new AppointmentService(
            fhir.client(),
            new AppointmentMapper(),
            crd,
            new CoverageService(fhir.client(), new CoverageMapper()),
            new PatientMapper(),
            ZoneId.of("Asia/Kolkata"));
  }

  @Test
  void createCallsAppointmentBookAndStoresTheCoverageInformation() {
    Extension coverageInformation = new Extension(CrdClient.COVERAGE_INFORMATION);
    when(crd.checkAppointment(any(Appointment.class), eq("p1"), eq("dr1"), eq("user-frontdesk")))
        .thenReturn(new CrdResult(List.of(coverageInformation), List.of()));
    LocalDateTime start = LocalDateTime.of(2026, 6, 1, 9, 30);

    service.createAppointment(
        new AppointmentRequest("p1", "dr1", start, start.plusMinutes(30), "MRI", "booked"),
        "user-frontdesk");

    Appointment stored = fhir.stored(Appointment.class, "1");
    assertThat(stored.getExtensionsByUrl(CrdClient.COVERAGE_INFORMATION)).hasSize(1);
  }

  @Test
  void createStoresMappedAppointmentAndReturnsTheStoredCopy() {
    LocalDateTime start = LocalDateTime.of(2026, 6, 1, 9, 30);
    AppointmentResponse appointment =
        service.createAppointment(
            new AppointmentRequest("p1", null, start, start.plusMinutes(30), null, "booked"), null);

    assertThat(fhir.created()).singleElement().isInstanceOf(Appointment.class);
    assertThat(appointment.id()).isEqualTo("1");
    assertThat(appointment.patientId()).isEqualTo("p1");
    assertThat(appointment.start().toLocalDateTime()).isEqualTo(start);
    assertThat(appointment.status()).isEqualTo("booked");
  }

  @Test
  void getReturnsStoredAppointment() {
    Appointment stored = new Appointment();
    fhir.givenStored(stored, "a1");

    assertThat(service.getAppointment("a1").getIdElement().getIdPart()).isEqualTo("a1");
  }

  @Test
  void getUnknownAppointmentThrowsNotFound() {
    assertThatThrownBy(() -> service.getAppointment("missing"))
        .isInstanceOf(ResourceNotFoundException.class)
        .hasMessage("Appointment with id 'missing' not found");
  }

  @Test
  void getPropagatesOtherServerErrors() {
    fhir.givenReadFails(Appointment.class, "x", new InternalErrorException("FHIR server error"));

    assertThatThrownBy(() -> service.getAppointment("x"))
        .isInstanceOf(InternalErrorException.class);
  }

  @Test
  void listsAppointmentsWherePatientIsAnActor() {
    Appointment stored = new Appointment();
    stored.setId("a1");
    fhir.givenSearchResult(Appointment.class, bundleOf(stored));

    assertThat(service.getAppointmentsForPatient("p1").items())
        .extracting(AppointmentResponse::id)
        .containsExactly("a1");
    assertThat(fhir.lastSearchCriteria(Appointment.class))
        .containsExactlyInAnyOrder("actor=Patient/p1");
  }

  @Test
  void upcomingAppointmentIsTheSoonestOneFromToday() {
    LocalDate before = LocalDate.now();

    service.getUpcomingAppointmentsForPatient("p1");

    List<String> criteria = fhir.lastSearchCriteria(Appointment.class);
    assertThat(criteria)
        .filteredOn(c -> !c.startsWith("date="))
        .containsExactlyInAnyOrder("actor=Patient/p1", "_sort=date", "_count=1");
    assertThat(criteria)
        .filteredOn(c -> c.startsWith("date="))
        .singleElement()
        .satisfies(
            c ->
                assertThat(LocalDate.parse(c.substring("date=ge".length())))
                    .isBetween(before, LocalDate.now()));
  }

  @Test
  void scheduleSearchesWholeDaysInTheClinicZone() {
    service.getSchedule(LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 5), null);

    assertThat(fhir.lastSearchCriteria(Appointment.class))
        .containsExactlyInAnyOrder(
            "date=ge2026-06-01T00:00:00+05:30", "date=lt2026-06-06T00:00:00+05:30", "_count=200");
  }

  @Test
  void scheduleCanBeLimitedToOnePractitioner() {
    service.getSchedule(LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 1), "dr1");

    assertThat(fhir.lastSearchCriteria(Appointment.class)).contains("actor=Practitioner/dr1");
  }

  @Test
  void scheduleReadsEveryPageSortedByStartWithPatientAndCoverage() {
    Bundle first = bundleOf(appointment("a2", "p2", "2026-06-01T11:00:00+05:30"), patient("p2"));
    first.addLink().setRelation(Bundle.LINK_NEXT).setUrl("page2");
    fhir.givenSearchResult(Appointment.class, first);
    fhir.givenPage(
        "page2", bundleOf(appointment("a1", "p1", "2026-06-01T09:00:00+05:30"), patient("p1")));
    Coverage coverage = new Coverage();
    coverage.setBeneficiary(new Reference("Patient/p1"));
    fhir.givenSearchResult(Coverage.class, bundleOf(coverage));

    var schedule = service.getSchedule(LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 1), null);

    assertThat(schedule.total()).isEqualTo(2);
    assertThat(schedule.items())
        .extracting(
            ScheduledAppointment::id,
            ScheduledAppointment::patientName,
            ScheduledAppointment::mrn,
            ScheduledAppointment::coverageStatus)
        .containsExactly(
            tuple("a1", "Test p1", "PX-p1", "active"), tuple("a2", "Test p2", "PX-p2", null));
    assertThat(fhir.searchCount(Coverage.class)).isEqualTo(1);
    assertThat(fhir.lastSearchCriteria(Coverage.class))
        .contains("status=active", "beneficiary=Patient/p1,Patient/p2");
  }

  @Test
  void scheduleKeepsAnAppointmentWhosePatientWasNotReturned() {
    fhir.givenSearchResult(
        Appointment.class, bundleOf(appointment("a1", "p1", "2026-06-01T09:00:00+05:30")));

    var schedule = service.getSchedule(LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 1), null);

    assertThat(schedule.items())
        .singleElement()
        .satisfies(
            item -> {
              assertThat(item.patientName()).isNull();
              assertThat(item.mrn()).isNull();
              assertThat(item.coverageStatus()).isNull();
            });
  }

  @ParameterizedTest
  @CsvSource({"2026-06-02,2026-06-01", "2026-06-01,2026-07-02"})
  void scheduleRejectsAReversedOrOverlongRange(LocalDate from, LocalDate to) {
    assertThatThrownBy(() -> service.getSchedule(from, to, null))
        .isInstanceOf(InvalidDateRangeException.class);
  }

  @ParameterizedTest
  @CsvSource({"booked,arrived", "booked,noshow", "booked,cancelled", "arrived,fulfilled"})
  void changesStatusAlongAnAllowedTransition(String from, String to) {
    givenAppointmentIn(from);

    assertThat(service.changeStatus("a1", to).status()).isEqualTo(to);
    assertThat(fhir.stored(Appointment.class, "a1").getStatus().toCode()).isEqualTo(to);
  }

  @ParameterizedTest
  @CsvSource({
    "booked,fulfilled",
    "booked,booked",
    "booked,waitlist",
    "booked,unknown-status",
    "arrived,booked",
    "arrived,noshow",
    "arrived,cancelled",
    "fulfilled,arrived",
    "noshow,arrived",
    "cancelled,booked",
    "pending,arrived"
  })
  void rejectsAnyOtherStatusChange(String from, String to) {
    givenAppointmentIn(from);

    assertThatThrownBy(() -> service.changeStatus("a1", to))
        .isInstanceOf(StatusTransitionException.class);
    assertThat(fhir.updated()).isEmpty();
  }

  @Test
  void changingAnUnknownAppointmentThrowsNotFound() {
    assertThatThrownBy(() -> service.changeStatus("missing", "arrived"))
        .isInstanceOf(ResourceNotFoundException.class);
  }

  private void givenAppointmentIn(String status) {
    Appointment stored = new Appointment();
    stored.setStatus(Appointment.AppointmentStatus.fromCode(status));
    fhir.givenStored(stored, "a1");
  }

  private static Appointment appointment(String id, String patientId, String start) {
    Appointment appointment = new Appointment();
    appointment.setId(id);
    appointment.setStartElement(new InstantType(start));
    appointment.addParticipant().setActor(new Reference("Patient/" + patientId));
    return appointment;
  }

  private static Patient patient(String id) {
    Patient patient = new Patient();
    patient.setId(id);
    patient.addName().setFamily(id).addGiven("Test");
    patient.addIdentifier().setSystem(PatientMapper.MRN_SYSTEM).setValue("PX-" + id);
    return patient;
  }
}
