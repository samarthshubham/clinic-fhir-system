package io.github.samarthshubham.clinic.service.pas;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.hl7.fhir.r4.model.Attachment;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DocumentReference;
import org.hl7.fhir.r4.model.Enumerations.DocumentReferenceStatus;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Reference;

final class CdexAttachmentBuilder {
  static final String PROFILE =
      "http://hl7.org/fhir/us/davinci-cdex/StructureDefinition/cdex-parameters-submit-attachment";

  private CdexAttachmentBuilder() {}

  static Parameters build(CdexTaskService.AttachmentRequest request, List<Content> content) {
    var out = new Parameters();
    out.getMeta().addProfile(PROFILE);
    out.addParameter().setName("TrackingId").setValue(request.association().copy().setType(null));
    out.addParameter().setName("AttachTo").setValue(new CodeType("preauthorization"));
    out.addParameter().setName("PayerId").setValue(request.payer().copy());
    out.addParameter().setName("OrganizationId").setValue(request.provider().copy());
    out.addParameter().setName("MemberId").setValue(request.member().copy().setType(null));
    for (Content file : content) {
      var document = new DocumentReference().setStatus(DocumentReferenceStatus.CURRENT);
      document
          .getMeta()
          .addProfile(
              "http://hl7.org/fhir/us/davinci-pas/StructureDefinition/profile-documentreference");
      document.setType(request.code().copy());
      document.addCategory(
          new CodeableConcept(
              new Coding(
                  "http://hl7.org/fhir/us/core/CodeSystem/us-core-documentreference-category",
                  "clinical-note",
                  "Clinical Note")));
      document.setSubject(new Reference().setIdentifier(request.member().copy().setType(null)));
      document
          .addContent()
          .setAttachment(
              new Attachment()
                  .setTitle(file.title())
                  .setContentType("text/plain")
                  .setData(file.text().getBytes(StandardCharsets.UTF_8)));
      var attachment = out.addParameter().setName("Attachment");
      attachment.addPart().setName("Code").setValue(request.code().copy());
      attachment.addPart().setName("Content").setResource(document);
    }
    return out;
  }

  record Content(String title, String text) {}
}
