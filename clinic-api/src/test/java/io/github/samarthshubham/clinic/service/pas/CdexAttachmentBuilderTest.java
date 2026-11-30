package io.github.samarthshubham.clinic.service.pas;

import static io.github.samarthshubham.clinic.support.GoldenFhir.assertMatchesGolden;

import java.util.List;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Identifier;
import org.junit.jupiter.api.Test;

class CdexAttachmentBuilderTest {
  @Test
  void usesTheTaskIdentifiersAndAllSelectedContent() {
    var request =
        new CdexTaskService.AttachmentRequest(
            "Patient/demo-member",
            id(CdexTaskService.REQUEST_SYSTEM, "PHP-PA-00137-documents"),
            id("http://praxishealthplan.example/fhir/identifier/payer-id", "PHP01"),
            id(CdexTaskService.NPI_SYSTEM, "1987654328"),
            id(CdexTaskService.MEMBER_SYSTEM, "PHP-10003"),
            new CodeableConcept(new Coding("http://loinc.org", "11506-3", "Progress note")));

    assertMatchesGolden(
        CdexAttachmentBuilder.build(
            request,
            List.of(
                new CdexAttachmentBuilder.Content(
                    "Follow-up exercise report",
                    "Progress note\n\nDiagnostic report: Follow-up exercise report"
                        + "\n\nConclusion recorded in the chart: "
                        + "Exercise stopped for fatigue. Sinus rhythm recovered promptly."))),
        "cdex/submit-attachment.json");
  }

  private static Identifier id(String system, String value) {
    return new Identifier().setSystem(system).setValue(value);
  }
}
