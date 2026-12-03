package io.github.samarthshubham.clinic.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.samarthshubham.clinic.dto.ClinicianAlert;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class LoggingSmsNotifierTest {

  @Test
  void logsMockSmsWithOnlyResourceReferences(CapturedOutput output) {
    new LoggingSmsNotifier()
        .send(new ClinicianAlert("Patient/p1", "Observation/o1", "Systolic BP above 180 mmHg"));

    assertThat(output)
        .contains(
            "[mock-sms] Clinician alert: Systolic BP above 180 mmHg for Patient/p1"
                + " (Observation/o1)");
  }

  @Test
  void omitsThePriorAuthorizationNumberFromMockSmsLogs(CapturedOutput output) {
    new LoggingSmsNotifier()
        .send(
            new ClinicianAlert(
                "Patient/p1",
                "Bundle/pa1",
                "Prior authorization approved, auth #PHP-PA-A6041E2F",
                ClinicianAlert.Kind.PRIOR_AUTH_DECISION));

    assertThat(output)
        .contains("[mock-sms] Clinician alert: Prior authorization decision for Patient/p1")
        .doesNotContain("PHP-PA-A6041E2F");
  }
}
