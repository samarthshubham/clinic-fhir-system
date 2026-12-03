package io.github.samarthshubham.clinic.service;

import io.github.samarthshubham.clinic.dto.ClinicianAlert;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class LoggingSmsNotifier implements Notifier {

  @Override
  public void send(ClinicianAlert alert) {
    String description =
        alert.kind() == ClinicianAlert.Kind.PRIOR_AUTH_DECISION
            ? "Prior authorization decision"
            : alert.reason();
    log.info(
        "[mock-sms] Clinician alert: {} for {} ({})",
        description,
        alert.patientReference(),
        alert.sourceReference());
  }
}
