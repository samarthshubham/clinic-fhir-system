package io.github.samarthshubham.clinic.service.pas;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import io.github.samarthshubham.clinic.dto.ClinicianAlert;
import io.github.samarthshubham.clinic.mapper.FlagMapper;
import java.time.Instant;
import java.util.UUID;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Meta;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.PractitionerRole;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.Task;
import org.hl7.fhir.r4.model.UrlType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class CdexTaskService {

  static final String REQUEST_SYSTEM =
      "http://praxishealthplan.example/fhir/identifier/document-request";
  private static final String PROFILE =
      "http://hl7.org/fhir/us/davinci-cdex/StructureDefinition/cdex-task-attachment-request";
  private static final String CDEX = "http://hl7.org/fhir/us/davinci-cdex/CodeSystem/cdex-temp";
  private static final String PAS = "http://hl7.org/fhir/us/davinci-pas/CodeSystem/PASTempCodes";
  private static final String PAYER_SYSTEM =
      "http://praxishealthplan.example/fhir/identifier/payer-id";
  static final String MEMBER_SYSTEM = "http://praxishealthplan.example/fhir/identifier/member-id";
  static final String NPI_SYSTEM = "http://hl7.org/fhir/sid/us-npi";

  private final IGenericClient fhir;
  private final PasDecisionService decisions;
  private final FlagMapper flags;
  private final String payerId;
  private final String submissionUrl;

  public CdexTaskService(
      IGenericClient fhir,
      PasDecisionService decisions,
      FlagMapper flags,
      @Value("${clinic.cdex.payer-id}") String payerId,
      @Value("${clinic.cdex.submission-url}") String submissionUrl) {
    this.fhir = fhir;
    this.decisions = decisions;
    this.flags = flags;
    this.payerId = payerId;
    this.submissionUrl = submissionUrl;
  }

  AttachmentRequest attachmentRequest(Task task) {
    if (task.getStatus() != Task.TaskStatus.REQUESTED) {
      throw unmatched();
    }
    var identifier =
        task.getIdentifier().stream()
            .filter(id -> hasCode(id.getType(), CDEX, "tracking-id"))
            .toList();
    var payer = task.getRequester().getIdentifier();
    var reason = task.getReasonReference().getIdentifier();
    if (identifier.size() != 1
        || !REQUEST_SYSTEM.equals(identifier.getFirst().getSystem())
        || !identifier.getFirst().hasValue()
        || !identifier.getFirst().getValue().matches("[A-Za-z0-9.-]{1,100}")
        || !task.getMeta().hasProfile(PROFILE)
        || task.hasModifierExtension()
        || task.getIntent() != Task.TaskIntent.ORDER
        || task.getStatus() != Task.TaskStatus.REQUESTED
        || !hasCode(task.getCode(), PAS, "attachment-request-code")
        || !"preauthorization".equals(task.getReasonCode().getText())
        || !hasCode(task.getReasonCode(), "http://hl7.org/fhir/claim-use", "preauthorization")
        || !PAYER_SYSTEM.equals(payer.getSystem())
        || !payerId.equals(payer.getValue())
        || !PasInquiryRequest.CLAIM_IDENTIFIER_SYSTEM.equals(reason.getSystem())
        || !reason.hasValue()
        || !reason.getValue().matches("PX-PA-[A-Za-z0-9.-]{1,64}")) {
      throw new InvalidTaskException(
          "The Task is not a supported CDex prior authorization request.");
    }
    var endpoints =
        task.getInput().stream()
            .filter(input -> hasCode(input.getType(), PAS, "payer-url"))
            .toList();
    if (submissionUrl.isBlank()
        || endpoints.size() != 1
        || !(endpoints.getFirst().getValue() instanceof UrlType url)
        || !submissionUrl.equals(url.getValue())
        || task.getInput().stream()
            .filter(input -> hasCode(input.getType(), PAS, "attachments-needed"))
            .noneMatch(
                input -> input.getValue() instanceof CodeableConcept concept && concept.hasCoding())
        || task.getInput().stream()
            .anyMatch(
                input ->
                    hasCode(input.getType(), CDEX, "questionnaire-context")
                        || hasCode(input.getType(), PAS, "questionnaire-context"))) {
      throw new InvalidTaskException(
          "The Task must authorize a coded request to the configured payer.");
    }
    var member =
        contained(task, "#patient", task.getFor(), Patient.class).getIdentifier().stream()
            .filter(id -> MEMBER_SYSTEM.equals(id.getSystem()) && id.hasValue())
            .findFirst()
            .orElseThrow(CdexTaskService::unmatched);
    var provider =
        contained(task, "#practitionerrole", task.getOwner(), PractitionerRole.class)
            .getOrganization()
            .getIdentifier();
    if (!NPI_SYSTEM.equals(provider.getSystem()) || !provider.hasValue()) {
      throw unmatched();
    }
    String key = identifier.getFirst().getValue();
    String patient =
        decisions
            .documentRequestPatient(reason.getValue(), key, member.getValue(), provider.getValue())
            .orElseThrow(CdexTaskService::unmatched);

    var attachmentCode =
        task.getInput().stream()
            .filter(input -> hasCode(input.getType(), PAS, "attachments-needed"))
            .map(Task.ParameterComponent::getValue)
            .filter(CodeableConcept.class::isInstance)
            .map(CodeableConcept.class::cast)
            .filter(concept -> hasCode(concept, "http://loinc.org", "11506-3"))
            .findFirst()
            .orElse(null);
    return new AttachmentRequest(
        patient, identifier.getFirst(), payer, provider, member, attachmentCode);
  }

  public StoredTask receive(Task task) {
    var request = attachmentRequest(task);
    String key = request.association().getValue();
    String patient = request.patient();
    var transaction = new Bundle().setType(Bundle.BundleType.TRANSACTION);
    var received = task.copy();
    received.setIdElement(null);
    received.setMeta(new Meta().addProfile(PROFILE));
    String taskUrl = "urn:uuid:" + UUID.randomUUID();
    transaction
        .addEntry()
        .setFullUrl(taskUrl)
        .setResource(received)
        .getRequest()
        .setMethod(Bundle.HTTPVerb.POST)
        .setUrl("Task")
        .setIfNoneExist("identifier=" + REQUEST_SYSTEM + "|" + key);
    String alertId =
        UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    var alert =
        new ClinicianAlert(
            patient,
            "Task/" + alertId,
            "Prior authorization documents requested",
            ClinicianAlert.Kind.PRIOR_AUTH_DOCUMENT_REQUEST);
    var flag = flags.toFhir(alert, Instant.now());
    ((Reference) flag.getExtensionByUrl(FlagMapper.FLAG_DETAIL_URL).getValue())
        .setReference(taskUrl);
    transaction
        .addEntry()
        .setFullUrl("urn:uuid:" + UUID.randomUUID())
        .setResource(flag)
        .getRequest()
        .setMethod(Bundle.HTTPVerb.POST)
        .setUrl("Flag")
        .setIfNoneExist(
            "identifier=" + FlagMapper.DOCUMENT_REQUEST_ALERT_IDENTIFIER_SYSTEM + "|" + alertId);
    var result = fhir.transaction().withBundle(transaction).execute();
    var first = result.getEntryFirstRep().getResponse();
    if (!first.hasLocation() || !first.hasStatus() || !first.getStatus().matches("20[01]( .*|)")) {
      throw new InternalErrorException("The document request transaction could not be confirmed");
    }
    var location = new IdType(first.getLocation());
    return new StoredTask(location.toUnqualified().getValue(), first.getStatus().startsWith("201"));
  }

  private static boolean hasCode(CodeableConcept concept, String system, String code) {
    return concept.getCoding().stream()
        .anyMatch(coding -> system.equals(coding.getSystem()) && code.equals(coding.getCode()));
  }

  private static <T extends Resource> T contained(
      Task task, String reference, Reference actual, Class<T> type) {
    if (!reference.equals(actual.getReference())) {
      throw unmatched();
    }
    var candidates =
        task.getContained().stream()
            .filter(type::isInstance)
            .map(type::cast)
            .filter(
                resource ->
                    reference.equals(resource.getIdPart())
                        || reference.substring(1).equals(resource.getIdPart()))
            .toList();
    if (candidates.size() != 1) {
      throw unmatched();
    }
    return candidates.getFirst();
  }

  private static InvalidTaskException unmatched() {
    return new InvalidTaskException(
        "The Task does not match a pending prior authorization at this clinic.");
  }

  record AttachmentRequest(
      String patient,
      Identifier association,
      Identifier payer,
      Identifier provider,
      Identifier member,
      CodeableConcept code) {}

  public record StoredTask(String reference, boolean created) {}

  public static class InvalidTaskException extends RuntimeException {
    InvalidTaskException(String message) {
      super(message);
    }
  }
}
