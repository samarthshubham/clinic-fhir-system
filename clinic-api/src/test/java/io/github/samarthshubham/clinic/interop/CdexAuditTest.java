package io.github.samarthshubham.clinic.interop;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.samarthshubham.clinic.support.FhirClientStub;
import org.hl7.fhir.r4.model.AuditEvent;
import org.junit.jupiter.api.Test;

class CdexAuditTest {

  @Test
  void recordsTheInteractionAndOutcomeWithoutPatientData() {
    var fhir = new FhirClientStub();
    var audit = new CdexAudit(fhir.client(), Runnable::run);

    audit.record(true, 201, "Task/cdx-4827/_history/1");
    audit.record(false, 403, null);
    audit.record(false, 503, null);
    assertThat(fhir.created())
        .map(AuditEvent.class::cast)
        .extracting(AuditEvent::getOutcome)
        .containsExactly(
            AuditEvent.AuditEventOutcome._0,
            AuditEvent.AuditEventOutcome._4,
            AuditEvent.AuditEventOutcome._8);
    var first = (AuditEvent) fhir.created().getFirst();
    assertThat(first.getEntityFirstRep().getWhat().getReference())
        .isEqualTo("Task/cdx-4827/_history/1");
    assertThat(first.getAgentFirstRep().getWho().getDisplay()).isEqualTo("payer-api");
  }
}
