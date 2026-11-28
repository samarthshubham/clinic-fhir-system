package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.service.ClaimSubmitService.utc;

import java.time.Instant;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.PractitionerRole;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Task;
import org.hl7.fhir.r4.model.UrlType;

final class CdexTaskBuilder {

  static final String PROFILE =
      "http://hl7.org/fhir/us/davinci-cdex/StructureDefinition/cdex-task-attachment-request";
  static final String CDEX = "http://hl7.org/fhir/us/davinci-cdex/CodeSystem/cdex-temp";
  static final String PAS = "http://hl7.org/fhir/us/davinci-pas/CodeSystem/PASTempCodes";
  static final String CASE_SYSTEM =
      "http://praxishealthplan.example/fhir/identifier/document-request";
  static final String PAYER_SYSTEM = "http://praxishealthplan.example/fhir/identifier/payer-id";
  static final String NPI = "http://hl7.org/fhir/sid/us-npi";

  private CdexTaskBuilder() {}

  static Task build(
      Identifier claim,
      String authorization,
      Patient member,
      Identifier memberNumber,
      String providerNpi,
      String payerId,
      String submissionUrl,
      Instant now) {
    var patient = new Patient();
    patient.setId("patient");
    patient.addIdentifier(
        memberNumber
            .copy()
            .setType(code("http://terminology.hl7.org/CodeSystem/v2-0203", "MB", "Member Number")));
    patient.addName(member.getNameFirstRep().copy());
    patient.setBirthDateElement(member.getBirthDateElement().copy());

    var provider = new PractitionerRole();
    provider.setId("practitionerrole");
    provider.setOrganization(
        new Reference().setIdentifier(new Identifier().setSystem(NPI).setValue(providerNpi)));

    var task = new Task();
    task.getMeta().addProfile(PROFILE);
    task.addContained(patient);
    task.addContained(provider);
    task.addIdentifier()
        .setSystem(CASE_SYSTEM)
        .setValue(authorization + "-documents")
        .setType(code(CDEX, "tracking-id", "Tracking Id"));
    task.setStatus(Task.TaskStatus.REQUESTED)
        .setIntent(Task.TaskIntent.ORDER)
        .setCode(code(PAS, "attachment-request-code", null))
        .setFor(new Reference("#patient"))
        .setOwner(new Reference("#practitionerrole"))
        .setRequester(
            new Reference()
                .setIdentifier(new Identifier().setSystem(PAYER_SYSTEM).setValue(payerId)))
        .setReasonCode(
            code("http://hl7.org/fhir/claim-use", "preauthorization", "Preauthorization")
                .setText("preauthorization"))
        .setReasonReference(new Reference().setIdentifier(claim.copy()))
        .setAuthoredOnElement(utc(now))
        .setLastModifiedElement(utc(now));
    task.addInput()
        .setType(code(PAS, "attachments-needed", null))
        .setValue(code("http://loinc.org", "11506-3", "Progress note"));
    task.addInput().setType(code(PAS, "payer-url", null)).setValue(new UrlType(submissionUrl));
    return task;
  }

  private static CodeableConcept code(String system, String code, String display) {
    return new CodeableConcept(new Coding(system, code, display));
  }
}
