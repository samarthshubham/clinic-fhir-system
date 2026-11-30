package io.github.samarthshubham.clinic.service.pas;

import io.github.samarthshubham.clinic.service.pas.PasClinicalDocuments.Content;
import java.util.List;
import org.hl7.fhir.r4.model.CodeType;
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
      var document =
          PasClinicalDocuments.reference(
              file,
              request.code(),
              new Reference().setIdentifier(request.member().copy().setType(null)));
      var attachment = out.addParameter().setName("Attachment");
      attachment.addPart().setName("Code").setValue(request.code().copy());
      attachment.addPart().setName("Content").setResource(document);
    }
    return out;
  }
}
