package io.github.samarthshubham.clinic.service;

import static io.github.samarthshubham.clinic.support.FhirClientStub.bundleOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.samarthshubham.clinic.client.CrdClient;
import io.github.samarthshubham.clinic.client.CrdResult;
import io.github.samarthshubham.clinic.config.PayerApiProperties;
import io.github.samarthshubham.clinic.mapper.CoverageMapper;
import io.github.samarthshubham.clinic.mapper.PatientMapper;
import io.github.samarthshubham.clinic.mapper.PractitionerMapper;
import io.github.samarthshubham.clinic.support.FhirClientStub;
import java.time.Duration;
import java.util.List;
import org.hl7.fhir.r4.model.Appointment;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Practitioner;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class CrdServiceTest {

  private FhirClientStub fhir;
  private CrdClient crdClient;
  private CrdService service;

  @BeforeEach
  void setUp() {
    fhir = new FhirClientStub();
    crdClient = mock(CrdClient.class);
    service =
        new CrdService(
            crdClient,
            new CoverageService(fhir.client(), new CoverageMapper()),
            new PatientService(fhir.client(), new PatientMapper()),
            new PractitionerService(fhir.client(), new PractitionerMapper()),
            new PayerApiProperties(
                "http://payer.test",
                "clinic-api",
                "secret",
                "system/Coverage.r",
                Duration.ofSeconds(2),
                "praxis-health-plan"));
    fhir.givenStored(new Patient(), "p1");
    fhir.givenStored(new Practitioner(), "dr1");
    fhir.givenStored(new Practitioner(), "user-frontdesk");
  }

  private void givenActiveCoverage() {
    givenActiveCoverageWith("praxis-health-plan");
  }

  private void givenActiveCoverageWith(String payerId) {
    Coverage coverage = new Coverage();
    coverage.setId("cov1");
    coverage.addPayor(
        new Reference("Organization/org1")
            .setIdentifier(
                new Identifier().setSystem(CoverageMapper.PAYER_SYSTEM).setValue(payerId)));
    fhir.givenSearchResultWhen(Coverage.class, bundleOf(coverage), "status=active");
  }

  @Test
  void checkOrderLinksTheActiveCoverageAndCallsOrderSign() {
    givenActiveCoverage();
    CrdResult answer = CrdResult.coverageUnknown();
    when(crdClient.orderSign(
            any(ServiceRequest.class), any(Patient.class), any(Coverage.class), any()))
        .thenReturn(answer);
    ServiceRequest order = new ServiceRequest();

    CrdResult result = service.checkOrder(order, "p1", "dr1");

    assertThat(result).isSameAs(answer);
    assertThat(order.getInsuranceFirstRep().getReference()).isEqualTo("Coverage/cov1");
    assertThat(fhir.lastSearchCriteria(Coverage.class)).contains("beneficiary=Patient/p1");
  }

  @Test
  void checkOrderWithoutCoverageSkipsTheHook() {
    ServiceRequest order = new ServiceRequest();

    assertThat(service.checkOrder(order, "p1", null)).isEqualTo(CrdResult.none());
    assertThat(order.hasInsurance()).isFalse();
    verifyNoInteractions(crdClient);
  }

  @Test
  void checkAppointmentWithoutAPractitionerStillSendsTheBookingUser() {
    givenActiveCoverage();
    CrdResult answer = new CrdResult(List.of(), List.of());
    when(crdClient.appointmentBook(
            any(Appointment.class),
            any(Patient.class),
            any(Coverage.class),
            isNull(),
            argThat(user -> "user-frontdesk".equals(user.getIdPart()))))
        .thenReturn(answer);

    assertThat(service.checkAppointment(new Appointment(), "p1", null, "user-frontdesk"))
        .isSameAs(answer);
  }

  @Test
  void checkAppointmentSendsTheBookedPractitionerAndTheBookingUserApart() {
    givenActiveCoverage();
    CrdResult answer = new CrdResult(List.of(), List.of());
    when(crdClient.appointmentBook(
            any(Appointment.class),
            any(Patient.class),
            any(Coverage.class),
            argThat(performer -> "dr1".equals(performer.getIdPart())),
            argThat(user -> "user-frontdesk".equals(user.getIdPart()))))
        .thenReturn(answer);

    assertThat(service.checkAppointment(new Appointment(), "p1", "dr1", "user-frontdesk"))
        .isSameAs(answer);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = "user-unknown")
  void aLoginWithoutAPractitionerSendsNoAppointmentBook(String bookingPractitionerId) {
    givenActiveCoverage();

    assertThat(service.checkAppointment(new Appointment(), "p1", "dr1", bookingPractitionerId))
        .isEqualTo(CrdResult.coverageUnknown());
    verifyNoInteractions(crdClient);
  }

  @Test
  void checkAppointmentWithoutCoverageSkipsTheHook() {
    assertThat(service.checkAppointment(new Appointment(), "p1", "dr1", "user-frontdesk"))
        .isEqualTo(CrdResult.none());
    verifyNoInteractions(crdClient);
  }

  @Test
  void coverageWithAnotherPayerSendsNothingToThePayer() {
    givenActiveCoverageWith("aetna");
    ServiceRequest order = new ServiceRequest();

    assertThat(service.checkOrder(order, "p1", "dr1")).isEqualTo(CrdResult.none());
    assertThat(service.checkAppointment(new Appointment(), "p1", "dr1", "user-frontdesk"))
        .isEqualTo(CrdResult.none());
    assertThat(order.hasInsurance()).isFalse();
    verifyNoInteractions(crdClient);
  }

  @Test
  void coverageWithoutAPayerIdentifierSendsNothingToThePayer() {
    Coverage coverage = new Coverage();
    coverage.setId("cov1");
    fhir.givenSearchResultWhen(Coverage.class, bundleOf(coverage), "status=active");

    assertThat(service.checkOrder(new ServiceRequest(), "p1", "dr1")).isEqualTo(CrdResult.none());
    verifyNoInteractions(crdClient);
  }
}
