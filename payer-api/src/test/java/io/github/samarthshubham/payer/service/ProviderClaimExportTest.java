package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.support.GoldenFhir.fixture;
import static org.assertj.core.api.Assertions.assertThat;

import ca.uhn.fhir.context.FhirContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import org.hl7.fhir.r4.model.ExplanationOfBenefit;
import org.junit.jupiter.api.Test;

class ProviderClaimExportTest {
  private final ObjectMapper mapper = new ObjectMapper();

  @Test
  void keepsClinicalClaimDetailsButRemovesFinancialAmountsAndUsesTheBasisProfile()
      throws Exception {
    var claim = eob("professional-claim-eob.json");
    assertThat(ProviderClaimExport.project(claim)).isTrue();
    assertThat(claim.path("meta").path("profile").get(0).asText())
        .endsWith("Professional-NonClinician-Basis|2.2.0");
    assertThat(claim.path("item").get(0).path("productOrService").isObject()).isTrue();
    assertThat(claim.toString())
        .contains("renderingnetworkstatus")
        .doesNotContain("\"amount\"", "\"currency\"", "\"net\"", "\"total\"");
    write("provider-professional-basis.json", claim);
  }

  @Test
  void keepsReviewActionsAndMasksAmountsInPriorAuthorizations() throws Exception {
    var authorization = eob("prior-authorization-eob.json");
    assertThat(ProviderClaimExport.project(authorization)).isTrue();
    assertThat(authorization.toString())
        .contains("extension-reviewActionCode")
        .doesNotContain("\"currency\"");
    assertThat(
            authorization
                .path("item")
                .get(0)
                .path("adjudication")
                .get(0)
                .path("amount")
                .path("extension")
                .get(0)
                .path("valueCode")
                .asText())
        .isEqualTo("masked");
    write("provider-prior-authorization.json", authorization);
  }

  @Test
  void refusesToLabelUnprofiledExplanationOfBenefitAsASupportedClaim() {
    assertThat(ProviderClaimExport.project(mapper.createObjectNode())).isFalse();
  }

  private ObjectNode eob(String name) throws Exception {
    var resource = fixture(ExplanationOfBenefit.class, "pdex/" + name);
    return (ObjectNode)
        mapper.readTree(FhirContext.forR4Cached().newJsonParser().encodeResourceToString(resource));
  }

  private void write(String name, ObjectNode resource) throws Exception {
    Path folder = Path.of("target", "fhir-out", "pdex");
    Files.createDirectories(folder);
    mapper.writerWithDefaultPrettyPrinter().writeValue(folder.resolve(name).toFile(), resource);
  }
}
