package io.github.samarthshubham.clinic.interop;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import java.time.Instant;
import java.util.Date;
import lombok.extern.slf4j.Slf4j;
import org.hl7.fhir.r4.model.AuditEvent;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Reference;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

@Slf4j
@Component
class CdexAudit {
  private final IGenericClient fhir;
  private final TaskExecutor executor;

  CdexAudit(IGenericClient fhir, @Qualifier("applicationTaskExecutor") TaskExecutor executor) {
    this.fhir = fhir;
    this.executor = executor;
  }

  void record(boolean payer, int status, String task) {
    var event = new AuditEvent();
    event.setType(
        new Coding(
            "http://terminology.hl7.org/CodeSystem/audit-event-type", "rest", "RESTful Operation"));
    event.addSubtype(new Coding("http://hl7.org/fhir/restful-interaction", "create", null));
    event.setAction(AuditEvent.AuditEventAction.C);
    event.setOutcome(
        status < 400
            ? AuditEvent.AuditEventOutcome._0
            : status < 500 ? AuditEvent.AuditEventOutcome._4 : AuditEvent.AuditEventOutcome._8);
    event.setOutcomeDesc("HTTP " + status);
    event.setRecorded(Date.from(Instant.now()));
    event
        .addAgent()
        .setRequestor(true)
        .setWho(new Reference().setDisplay(payer ? "payer-api" : "anonymous"));
    event.getSource().setObserver(new Reference().setDisplay("clinic-api"));
    var entity = event.addEntity().setName("POST /fhir/Task");
    if (task != null) {
      entity.setWhat(new Reference(task));
    }
    executor.execute(
        () -> {
          try {
            fhir.create().resource(event).execute();
          } catch (RuntimeException e) {
            log.warn("Could not write the CDex AuditEvent");
          }
        });
  }
}
