package io.github.samarthshubham.clinic.service.pas;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.ReferenceClientParam;
import io.github.samarthshubham.clinic.client.CdexAttachmentClient;
import io.github.samarthshubham.clinic.dto.CdexAttachmentRequest;
import io.github.samarthshubham.clinic.dto.CdexDocument;
import io.github.samarthshubham.clinic.dto.CdexDocument.Kind;
import io.github.samarthshubham.clinic.exception.DocumentationConflictException;
import io.github.samarthshubham.clinic.exception.ReferenceValidationException;
import io.github.samarthshubham.clinic.exception.ResourceNotFoundException;
import io.github.samarthshubham.clinic.mapper.EncounterMapper;
import io.github.samarthshubham.clinic.mapper.FlagMapper;
import io.github.samarthshubham.clinic.service.AlertService;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Flag;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Task;
import org.springframework.stereotype.Service;

@Service
public class CdexAttachmentService {
  private final IGenericClient fhir;
  private final CdexTaskService tasks;
  private final CdexAttachmentClient payer;
  private final AlertService alerts;

  public CdexAttachmentService(
      IGenericClient fhir, CdexTaskService tasks, CdexAttachmentClient payer, AlertService alerts) {
    this.fhir = fhir;
    this.tasks = tasks;
    this.payer = payer;
    this.alerts = alerts;
  }

  public List<CdexDocument> choices(String alertId) {
    Case request = activeCase(alertId);
    var binding = binding(request);
    return Stream.concat(
            find(DiagnosticReport.class, binding.patient()),
            find(Encounter.class, binding.patient()))
        .map(record -> document(record, binding.patient()))
        .filter(Objects::nonNull)
        .map(Document::choice)
        .toList();
  }

  public synchronized void submit(String alertId, CdexAttachmentRequest selection) {
    Case request = activeCase(alertId);
    if (request.task().getStatus() == Task.TaskStatus.COMPLETED) {
      alerts.acknowledge(alertId);
      return;
    }
    var binding = binding(request);
    List<CdexAttachmentBuilder.Content> documents =
        selection.documents().stream()
            .distinct()
            .map(choice -> load(choice, binding.patient()))
            .toList();
    payer.submit(CdexAttachmentBuilder.build(binding, documents));
    Task completed =
        request
            .task()
            .copy()
            .setStatus(Task.TaskStatus.COMPLETED)
            .setLastModified(Date.from(Instant.now()));
    fhir.update().resource(completed).execute();
    alerts.acknowledge(alertId);
  }

  private Case activeCase(String alertId) {
    var flag = read(Flag.class, alertId);
    var detail = flag.getExtensionByUrl(FlagMapper.FLAG_DETAIL_URL);
    if (flag.getIdentifier().stream()
            .noneMatch(
                id -> FlagMapper.DOCUMENT_REQUEST_ALERT_IDENTIFIER_SYSTEM.equals(id.getSystem()))
        || detail == null
        || !(detail.getValue() instanceof Reference reference)
        || reference.getReferenceElement().isAbsolute()
        || !"Task".equals(reference.getReferenceElement().getResourceType())
        || !reference.getReferenceElement().hasIdPart()) {
      throw new ResourceNotFoundException("Document request", alertId);
    }
    return new Case(flag, read(Task.class, reference.getReferenceElement().getIdPart()));
  }

  private CdexTaskService.AttachmentRequest binding(Case request) {
    try {
      var binding = tasks.attachmentRequest(request.task());
      if (binding.code() == null || !samePatient(request.flag().getSubject(), binding.patient())) {
        throw inactive();
      }
      return binding;
    } catch (CdexTaskService.InvalidTaskException e) {
      throw inactive();
    }
  }

  private CdexAttachmentBuilder.Content load(
      CdexAttachmentRequest.Selection choice, String patient) {
    Resource record =
        switch (choice.kind()) {
          case REPORT -> read(DiagnosticReport.class, choice.id());
          case NOTE -> read(Encounter.class, choice.id());
        };
    var document = document(record, patient);
    if (document == null) {
      throw new ReferenceValidationException(record.fhirType(), choice.id());
    }
    return document.content();
  }

  private Document document(Resource resource, String patient) {
    if (resource instanceof DiagnosticReport report
        && samePatient(report.getSubject(), patient)
        && report.hasConclusion()
        && reportEncounterMatches(report, patient)
        && (report.getStatus() == DiagnosticReport.DiagnosticReportStatus.FINAL
            || report.getStatus() == DiagnosticReport.DiagnosticReportStatus.AMENDED
            || report.getStatus() == DiagnosticReport.DiagnosticReportStatus.CORRECTED)) {
      String title = report.getCode().hasText() ? report.getCode().getText() : "Diagnostic report";
      return document(
          Kind.REPORT,
          report.getIdPart(),
          title,
          "Progress note\n\nDiagnostic report: "
              + title
              + "\n\nConclusion recorded in the chart: "
              + report.getConclusion());
    }
    if (resource instanceof Encounter encounter
        && samePatient(encounter.getSubject(), patient)
        && encounter.getStatus() != Encounter.EncounterStatus.ENTEREDINERROR) {
      var note = encounter.getExtensionByUrl(EncounterMapper.NOTE_EXTENSION_URL);
      if (note != null && note.getValue() instanceof StringType value && value.hasValue()) {
        String title =
            encounter.getPeriod().hasStart()
                ? "Visit note · "
                    + encounter.getPeriod().getStartElement().getValueAsString().split("T", 2)[0]
                : "Visit note";
        return document(Kind.NOTE, encounter.getIdPart(), title, value.getValueAsString());
      }
    }
    return null;
  }

  private boolean reportEncounterMatches(DiagnosticReport report, String patient) {
    if (!report.hasEncounter()) {
      return true;
    }
    var encounter = report.getEncounter().getReferenceElement();
    if (encounter.isAbsolute()
        || !encounter.hasIdPart()
        || !"Encounter".equals(encounter.getResourceType())) {
      return false;
    }
    try {
      return samePatient(read(Encounter.class, encounter.getIdPart()).getSubject(), patient);
    } catch (ResourceNotFoundException e) {
      return false;
    }
  }

  private static Document document(Kind kind, String id, String title, String content) {
    if (content.isBlank() || content.getBytes(StandardCharsets.UTF_8).length > 262144) {
      return null;
    }
    String display = title.length() > 250 ? title.substring(0, 250) : title;
    return new Document(
        new CdexDocument(kind, id, display), new CdexAttachmentBuilder.Content(display, content));
  }

  private static boolean samePatient(Reference reference, String patient) {
    var id = reference.getReferenceElement();
    return !id.isAbsolute() && patient.equals(id.toUnqualifiedVersionless().getValue());
  }

  private <T extends Resource> Stream<T> find(Class<T> kind, String patient) {
    return ca.uhn.fhir.util.BundleUtil.toListOfResourcesOfType(
        fhir.getFhirContext(),
        fhir.search()
            .forResource(kind)
            .where(new ReferenceClientParam("subject").hasId(patient))
            .returnBundle(Bundle.class)
            .execute(),
        kind)
        .stream();
  }

  private <T extends Resource> T read(Class<T> type, String id) {
    try {
      return fhir.read().resource(type).withId(id).execute();
    } catch (ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException e) {
      throw new ResourceNotFoundException(type.getSimpleName(), id);
    }
  }

  private static DocumentationConflictException inactive() {
    return new DocumentationConflictException("This document request is no longer available");
  }

  private record Case(Flag flag, Task task) {}

  private record Document(CdexDocument choice, CdexAttachmentBuilder.Content content) {}
}
