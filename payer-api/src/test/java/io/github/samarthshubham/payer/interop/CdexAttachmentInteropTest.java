package io.github.samarthshubham.payer.interop;

import static io.github.samarthshubham.payer.support.FhirClientStub.bundleOf;
import static io.github.samarthshubham.payer.support.GoldenFhir.fixture;
import static org.assertj.core.api.Assertions.assertThat;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import io.github.samarthshubham.payer.service.TokenService;
import io.github.samarthshubham.payer.support.FhirClientStub;
import io.github.samarthshubham.payer.support.TestAuth;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Claim;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.DocumentReference;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.convention.TestBean;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "payer.cdex.clinic-npi=1987654328")
class CdexAttachmentInteropTest {
  private static final FhirClientStub HAPI = new FhirClientStub();
  private static final String BASE = "http://praxishealthplan.example/fhir/";
  @TestBean private IGenericClient fhirClient;
  @Autowired private TokenService tokens;
  @LocalServerPort private int port;
  private Claim claim;
  private ClaimResponse decision;
  private Parameters golden;

  static IGenericClient fhirClient() {
    return HAPI.client();
  }

  @BeforeEach
  void bindRequestedAuthorization() {
    HAPI.reset();
    golden = fixture(Parameters.class, "cdex/submit-attachment.json");
    claim = new Claim().setStatus(Claim.ClaimStatus.ACTIVE).setUse(Claim.Use.PREAUTHORIZATION);
    claim.setId("Claim/c1");
    claim.getMeta().setVersionId("4").addTag(BASE + "CodeSystem/pas-submitter", "clinic-api", null);
    claim.getMeta().addTag(BASE + "CodeSystem/cdex-delivery", "requested", null);
    claim.setPatient(
        new Reference("Patient/m1")
            .setIdentifier(
                new Identifier().setSystem(BASE + "identifier/member-id").setValue("PHP-10003")));
    claim.setProvider(
        new Reference()
            .setIdentifier(
                new Identifier()
                    .setSystem("http://hl7.org/fhir/sid/us-npi")
                    .setValue("1987654328")));
    decision =
        (ClaimResponse)
            fixture(Bundle.class, "pas/response-pended.json").getEntryFirstRep().getResource();
    decision
        .setPreAuthRef("PHP-PA-00137")
        .setRequest(new Reference("Claim/c1"))
        .setPatient(new Reference("Patient/m1"));
    HAPI.givenSearchResult(ClaimResponse.class, bundleOf(decision, claim));
  }

  @Test
  void acceptsGoldenSubmissionAndUsesOneVersionProtectedTransaction() throws Exception {
    var response = post(golden, "clinic-api", TestAuth.CLIENT_SCOPES);
    assertThat(response.statusCode()).withFailMessage(response.body()).isEqualTo(200);
    assertThat(response.body()).isEmpty();

    var tx = HAPI.transactions().getFirst();
    assertThat(tx.getEntry()).hasSize(2);
    var document = (DocumentReference) tx.getEntryFirstRep().getResource();
    assertThat(document.getSubject().getReference()).isEqualTo("Patient/m1");
    assertThat(document.getContentFirstRep().getAttachment().getData()).isNotEmpty();
    var update = tx.getEntry().getLast();
    var stored = (Claim) update.getResource();
    assertThat(update.getRequest().getIfMatch()).isEqualTo("W/\"4\"");
    assertThat(stored.getMeta().getTag(BASE + "CodeSystem/cdex-delivery", "received")).isNotNull();
    assertThat(stored.getSupportingInfoFirstRep().getValueReference().getReference())
        .isEqualTo(tx.getEntryFirstRep().getFullUrl());

    HAPI.givenSearchResult(ClaimResponse.class, bundleOf(decision, stored));
    assertThat(post(golden, "clinic-api", TestAuth.CLIENT_SCOPES).statusCode()).isEqualTo(200);
    assertThat(HAPI.transactions()).hasSize(1);
  }

  @Test
  void rejectsAnUnenrolledClientOrAReadOnlyCredential() throws Exception {
    assertThat(post(golden, "other-practice", TestAuth.CLIENT_SCOPES).statusCode()).isEqualTo(403);
    assertThat(post(golden, "clinic-api", List.of("system/Claim.r")).statusCode()).isEqualTo(403);
    assertThat(HAPI.transactions()).isEmpty();
  }

  @Test
  void rejectsUnmatchedMemberAndExternalContent() throws Exception {
    claim.getPatient().getIdentifier().setValue("another-member");
    assertThat(post(golden, "clinic-api", TestAuth.CLIENT_SCOPES).statusCode()).isEqualTo(404);

    var document =
        (DocumentReference) golden.getParameter().getLast().getPart().getLast().getResource();
    document.getContentFirstRep().getAttachment().setUrl("https://invalid.example/document");
    assertThat(post(golden, "clinic-api", TestAuth.CLIENT_SCOPES).statusCode()).isEqualTo(400);
    assertThat(HAPI.transactions()).isEmpty();
  }

  private HttpResponse<String> post(Parameters body, String client, List<String> scopes)
      throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/fhir/Claim/$submit-attachment"))
                .header("Content-Type", "application/fhir+json")
                .header(
                    "Authorization",
                    "Bearer " + tokens.issueSystemToken(client, scopes).accessToken())
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        FhirContext.forR4Cached().newJsonParser().encodeResourceToString(body)))
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }
}
