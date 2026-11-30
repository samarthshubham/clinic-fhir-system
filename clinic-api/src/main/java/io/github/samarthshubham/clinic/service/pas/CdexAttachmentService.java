package io.github.samarthshubham.clinic.service.pas;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import io.github.samarthshubham.clinic.client.CdexAttachmentClient;
import io.github.samarthshubham.clinic.dto.CdexAttachmentRequest;
import io.github.samarthshubham.clinic.dto.CdexDocument;
import io.github.samarthshubham.clinic.exception.DocumentationConflictException;
import io.github.samarthshubham.clinic.exception.ResourceNotFoundException;
import io.github.samarthshubham.clinic.mapper.FlagMapper;
import io.github.samarthshubham.clinic.service.AlertService;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.hl7.fhir.r4.model.Flag;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.Task;
import org.springframework.stereotype.Service;

@Service
public class CdexAttachmentService {
  private final IGenericClient fhir;
  private final CdexTaskService tasks;
  private final CdexAttachmentClient payer;
  private final AlertService alerts;
  private final PasClinicalDocuments clinicalDocuments;

  public CdexAttachmentService(
      IGenericClient fhir,
      CdexTaskService tasks,
      CdexAttachmentClient payer,
      AlertService alerts,
      PasClinicalDocuments clinicalDocuments) {
    this.fhir = fhir;
    this.tasks = tasks;
    this.payer = payer;
    this.alerts = alerts;
    this.clinicalDocuments = clinicalDocuments;
  }

  public List<CdexDocument> choices(String alertId) {
    return clinicalDocuments.choices(binding(activeCase(alertId)).patient());
  }

  public synchronized void submit(String alertId, CdexAttachmentRequest selection) {
    Case request = activeCase(alertId);
    if (request.task().getStatus() == Task.TaskStatus.COMPLETED) {
      alerts.acknowledge(alertId);
      return;
    }
    var binding = binding(request);
    var documents = clinicalDocuments.load(selection.documents(), binding.patient());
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
      if (binding.code() == null
          || !PasClinicalDocuments.samePatient(request.flag().getSubject(), binding.patient())) {
        throw inactive();
      }
      return binding;
    } catch (CdexTaskService.InvalidTaskException e) {
      throw inactive();
    }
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
}
