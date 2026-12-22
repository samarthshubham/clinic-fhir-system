package io.github.samarthshubham.clinic.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.samarthshubham.clinic.client.PdexClient;
import io.github.samarthshubham.clinic.config.PayerApiProperties;
import io.github.samarthshubham.clinic.dto.PatientResponse;
import io.github.samarthshubham.clinic.mapper.CoverageMapper;
import io.github.samarthshubham.clinic.mapper.InsuranceMapper;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.ExplanationOfBenefit;
import org.junit.jupiter.api.Test;

class InsuranceServiceTest {
  private static final String PATIENT = "p1";
  private static final String PAYER = "praxis-health-plan";

  private final CoverageService coverages = mock(CoverageService.class);
  private final PatientService patients = mock(PatientService.class);
  private final PdexClient payer = mock(PdexClient.class);
  private final InsuranceService service =
      new InsuranceService(
          coverages,
          patients,
          payer,
          new PayerApiProperties(
              "http://payer.test", "clinic", "test-secret", "", Duration.ofSeconds(2), PAYER),
          new InsuranceMapper(new CoverageMapper()));

  @Test
  void noLinkedCoverageDoesNotSendPatientInformationToThePayer() {
    when(coverages.memberIdForPayer(PATIENT, PAYER)).thenReturn(Optional.empty());

    assertThat(service.get(PATIENT).coverage()).isNull();
    verifyNoInteractions(patients, payer);
  }

  @Test
  void aMissingFullBirthDateDoesNotMakeAnExchange() {
    when(coverages.memberIdForPayer(PATIENT, PAYER)).thenReturn(Optional.of("PHP-10001"));
    givenBirthday(null);

    assertThat(service.get(PATIENT).claims()).isEmpty();
    verifyNoInteractions(payer);
  }

  @Test
  void noIdentityMatchLeavesCoverageUnlinked() {
    when(coverages.memberIdForPayer(PATIENT, PAYER)).thenReturn(Optional.of("PHP-10001"));
    givenBirthday("1980-01-01");
    when(payer.exchange("PHP-10001", LocalDate.of(1980, 1, 1))).thenReturn(Optional.empty());

    assertThat(service.get(PATIENT).coverage()).isNull();
  }

  @Test
  void sendsTheBoundMemberCredentialToBothPatientAccessSearches() {
    when(coverages.memberIdForPayer(PATIENT, PAYER)).thenReturn(Optional.of("PHP-10001"));
    givenBirthday("1980-01-01");
    var token = new PdexClient.MemberAccess("member.jwt", "payer-member", "patient/*.rs");
    when(payer.exchange("PHP-10001", LocalDate.of(1980, 1, 1))).thenReturn(Optional.of(token));
    when(payer.coverages(token)).thenReturn(List.of(new Coverage().setSubscriberId("PHP-10001")));
    when(payer.benefits(token))
        .thenReturn(List.of(new ExplanationOfBenefit().setUse(ExplanationOfBenefit.Use.CLAIM)));

    var response = service.get(PATIENT);

    assertThat(response.coverage().memberId()).isEqualTo("PHP-10001");
    assertThat(response.claims()).hasSize(1);
  }

  private void givenBirthday(String dob) {
    when(patients.getPatient(PATIENT))
        .thenReturn(
            new PatientResponse(PATIENT, null, null, dob, null, null, null, true, null, null));
  }
}
