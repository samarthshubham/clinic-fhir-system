package io.github.samarthshubham.payer.service;

import static org.assertj.core.api.Assertions.assertThat;

import ca.uhn.fhir.context.FhirContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Task;
import org.junit.jupiter.api.Test;

class CdexTaskBuilderTest {

  private static final FhirContext FHIR = FhirContext.forR4Cached();

  @Test
  void buildsTheCodedDocumentRequestFromTheGoldenContract() throws IOException {
    var patient = new Patient();
    patient.addName().setFamily("Example").addGiven("Demo");
    patient.setBirthDateElement(new DateType("1974-11-04"));
    Task request =
        CdexTaskBuilder.build(
            new Identifier()
                .setSystem("http://praxis.clinic/fhir/identifier/claim")
                .setValue("PX-PA-example-4827"),
            "PHP-PA-CDX4827",
            patient,
            new Identifier()
                .setSystem("http://praxishealthplan.example/fhir/identifier/member-id")
                .setValue("PHP-DEMO-4827"),
            "1987654328",
            "PHP01",
            "http://praxishealthplan.example/fhir/Claim/$submit-attachment",
            Instant.parse("2026-08-21T09:00:00Z"));
    var parser = FHIR.newJsonParser();
    try (var input = getClass().getResourceAsStream("/fixtures/davinci/cdex/task-request.json")) {
      Task golden =
          parser.parseResource(
              Task.class, new String(input.readAllBytes(), StandardCharsets.UTF_8));
      assertThat(parser.encodeResourceToString(request))
          .isEqualTo(parser.encodeResourceToString(golden));
    }
    var output = Path.of("target/fhir-out/cdex");
    Files.createDirectories(output);
    Files.writeString(
        output.resolve("task-request.json"),
        parser.setPrettyPrint(true).encodeResourceToString(request));
  }
}
