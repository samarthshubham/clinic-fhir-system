package io.github.samarthshubham.clinic.service.pas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import io.github.samarthshubham.clinic.client.CdexAttachmentClient;
import io.github.samarthshubham.clinic.dto.CdexAttachmentRequest;
import io.github.samarthshubham.clinic.dto.CdexDocument.Kind;
import io.github.samarthshubham.clinic.exception.DocumentationConflictException;
import io.github.samarthshubham.clinic.exception.ReferenceValidationException;
import io.github.samarthshubham.clinic.mapper.EncounterMapper;
import io.github.samarthshubham.clinic.mapper.FlagMapper;
import io.github.samarthshubham.clinic.service.AlertService;
import java.util.List;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.DocumentReference;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Flag;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Task;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CdexAttachmentServiceTest {
  private final IGenericClient fhir = mock(IGenericClient.class, RETURNS_DEEP_STUBS);
  private final CdexTaskService tasks = mock(CdexTaskService.class);
  private final CdexAttachmentClient payer = mock(CdexAttachmentClient.class);
  private final AlertService alerts = mock(AlertService.class);
  private final CdexAttachmentService service =
      new CdexAttachmentService(fhir, tasks, payer, alerts, new PasClinicalDocuments(fhir));
  private final Task task = new Task().setStatus(Task.TaskStatus.REQUESTED);
  private final Flag flag = new Flag().setSubject(new Reference("Patient/p1"));
  private final DiagnosticReport report =
      new DiagnosticReport()
          .setSubject(new Reference("Patient/p1"))
          .setStatus(DiagnosticReport.DiagnosticReportStatus.FINAL)
          .setConclusion("No acute findings");
  private final Encounter encounter =
      new Encounter()
          .setSubject(new Reference("Patient/p1"))
          .setStatus(Encounter.EncounterStatus.FINISHED);

  @BeforeEach
  void setUp() {
    flag.addIdentifier()
        .setSystem(FlagMapper.DOCUMENT_REQUEST_ALERT_IDENTIFIER_SYSTEM)
        .setValue("a");
    flag.addExtension(FlagMapper.FLAG_DETAIL_URL, new Reference("Task/t1"));
    report.setId("DiagnosticReport/r1");
    encounter.setId("Encounter/e1");
    encounter.addExtension(EncounterMapper.NOTE_EXTENSION_URL, new StringType("Reviewed report"));
    when(fhir.read().resource(Flag.class).withId("a").execute()).thenReturn(flag);
    when(fhir.read().resource(Task.class).withId("t1").execute()).thenReturn(task);
    when(tasks.attachmentRequest(task))
        .thenReturn(
            new CdexTaskService.AttachmentRequest(
                "Patient/p1",
                new Identifier().setValue("request"),
                new Identifier(),
                new Identifier(),
                new Identifier().setValue("member"),
                new CodeableConcept(new Coding("http://loinc.org", "11506-3", null))));
  }

  @Test
  void selectsOnlyTheMatchedPatientsReportsAndNotes() {
    when(fhir.getFhirContext()).thenReturn(FhirContext.forR4Cached());
    var notOurs = report.copy().setSubject(new Reference("Patient/p2"));
    Bundle reports = new Bundle();
    reports.addEntry().setResource(report);
    reports.addEntry().setResource(notOurs);
    Bundle encounters = new Bundle();
    encounters.addEntry().setResource(encounter);
    when(fhir.search()
            .forResource(DiagnosticReport.class)
            .where(any(ca.uhn.fhir.rest.gclient.ICriterion.class))
            .returnBundle(Bundle.class)
            .execute())
        .thenReturn(reports);
    when(fhir.search()
            .forResource(Encounter.class)
            .where(any(ca.uhn.fhir.rest.gclient.ICriterion.class))
            .returnBundle(Bundle.class)
            .execute())
        .thenReturn(encounters);
    assertThat(service.choices("a"))
        .extracting(io.github.samarthshubham.clinic.dto.CdexDocument::id)
        .containsExactly("r1", "e1");
  }

  @Test
  void sendsOwnedDocumentsThenCompletesTheRequest() {
    when(fhir.read().resource(DiagnosticReport.class).withId("r1").execute()).thenReturn(report);
    when(fhir.read().resource(Encounter.class).withId("e1").execute()).thenReturn(encounter);
    service.submit(
        "a",
        choices(
            new CdexAttachmentRequest.Selection(Kind.REPORT, "r1"),
            new CdexAttachmentRequest.Selection(Kind.NOTE, "e1")));

    var sent = ArgumentCaptor.forClass(Parameters.class);
    verify(payer).submit(sent.capture());
    var files =
        sent.getValue().getParameter().stream()
            .filter(p -> "Attachment".equals(p.getName()))
            .map(p -> (DocumentReference) p.getPart().get(1).getResource())
            .toList();
    assertThat(files).hasSize(2);
    assertThat(
            new String(
                files.getFirst().getContentFirstRep().getAttachment().getData(),
                java.nio.charset.StandardCharsets.UTF_8))
        .startsWith("Progress note")
        .contains("Conclusion recorded in the chart: No acute findings");
    var completed = ArgumentCaptor.forClass(Task.class);
    verify(fhir.update()).resource(completed.capture());
    assertThat(completed.getValue().getStatus()).isEqualTo(Task.TaskStatus.COMPLETED);
    verify(alerts).acknowledge("a");
  }

  @Test
  void declinesAReportOwnedByAnotherPatientBeforeSendingAnyData() {
    when(fhir.read().resource(DiagnosticReport.class).withId("r1").execute())
        .thenReturn(report.setSubject(new Reference("Patient/p2")));
    assertThatThrownBy(
            () ->
                service.submit(
                    "a", choices(new CdexAttachmentRequest.Selection(Kind.REPORT, "r1"))))
        .isInstanceOf(ReferenceValidationException.class);
    verify(payer, never()).submit(any());
  }

  @Test
  void rejectsAReportLinkedToAnotherPatientsEncounter() {
    report.setEncounter(new Reference("Encounter/e1"));
    when(fhir.read().resource(DiagnosticReport.class).withId("r1").execute()).thenReturn(report);
    when(fhir.read().resource(Encounter.class).withId("e1").execute())
        .thenReturn(encounter.setSubject(new Reference("Patient/p2")));
    assertThatThrownBy(
            () ->
                service.submit(
                    "a", choices(new CdexAttachmentRequest.Selection(Kind.REPORT, "r1"))))
        .isInstanceOf(ReferenceValidationException.class);
    verify(payer, never()).submit(any());
  }

  @Test
  void declinesARequestWithAnUnmatchedAlertSubject() {
    flag.setSubject(new Reference("Patient/p2"));
    assertThatThrownBy(() -> service.choices("a"))
        .isInstanceOf(DocumentationConflictException.class);
  }

  @Test
  void retriesAcknowledgmentAfterTheTaskWasCompleted() {
    task.setStatus(Task.TaskStatus.COMPLETED);
    service.submit("a", choices(new CdexAttachmentRequest.Selection(Kind.NOTE, "e1")));
    verify(alerts).acknowledge("a");
    verify(payer, never()).submit(any());
  }

  private static CdexAttachmentRequest choices(CdexAttachmentRequest.Selection... selections) {
    return new CdexAttachmentRequest(List.of(selections));
  }
}
