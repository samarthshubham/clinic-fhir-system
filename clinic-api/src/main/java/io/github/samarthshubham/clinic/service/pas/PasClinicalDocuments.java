package io.github.samarthshubham.clinic.service.pas;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.ReferenceClientParam;
import io.github.samarthshubham.clinic.dto.CdexAttachmentRequest.Selection;
import io.github.samarthshubham.clinic.dto.CdexDocument;
import io.github.samarthshubham.clinic.dto.CdexDocument.Kind;
import io.github.samarthshubham.clinic.exception.ReferenceValidationException;
import io.github.samarthshubham.clinic.exception.ResourceNotFoundException;
import io.github.samarthshubham.clinic.mapper.EncounterMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.Attachment;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.DocumentReference;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Enumerations.DocumentReferenceStatus;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.StringType;
import org.springframework.stereotype.Service;

@Service
public class PasClinicalDocuments {

  private final IGenericClient fhir;

  public PasClinicalDocuments(IGenericClient fhir) {
    this.fhir = fhir;
  }

  List<CdexDocument> choices(String patient) {
    return Stream.concat(find(DiagnosticReport.class, patient), find(Encounter.class, patient))
        .map(record -> document(record, patient))
        .filter(Objects::nonNull)
        .map(Document::choice)
        .toList();
  }

  List<Content> load(List<Selection> selections, String patient) {
    return selections.stream().distinct().map(choice -> load(choice, patient)).toList();
  }

  static DocumentReference reference(Content file, CodeableConcept type, Reference subject) {
    var document = new DocumentReference().setStatus(DocumentReferenceStatus.CURRENT);
    document
        .getMeta()
        .addProfile(
            "http://hl7.org/fhir/us/davinci-pas/StructureDefinition/profile-documentreference");
    document.setType(type.copy());
    document.addCategory(
        new CodeableConcept(
            new Coding(
                "http://hl7.org/fhir/us/core/CodeSystem/us-core-documentreference-category",
                "clinical-note",
                "Clinical Note")));
    document.setSubject(subject);
    document
        .addContent()
        .setAttachment(
            new Attachment()
                .setTitle(file.title())
                .setContentType("text/plain")
                .setData(file.text().getBytes(StandardCharsets.UTF_8)));
    return document;
  }

  private Content load(Selection choice, String patient) {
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
    return new Document(new CdexDocument(kind, id, display), new Content(display, content));
  }

  static boolean samePatient(Reference reference, String patient) {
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

  record Content(String title, String text) {}

  private record Document(CdexDocument choice, Content content) {}
}
