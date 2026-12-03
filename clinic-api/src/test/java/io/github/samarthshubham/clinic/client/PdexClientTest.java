package io.github.samarthshubham.clinic.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ca.uhn.fhir.context.FhirContext;
import io.github.samarthshubham.clinic.config.PayerApiProperties;
import io.github.samarthshubham.clinic.exception.InsuranceUnavailableException;
import java.time.Duration;
import java.time.LocalDate;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.ExplanationOfBenefit;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class PdexClientTest {
  private static final String PAYER = "http://payer.test";
  private static final FhirContext FHIR = FhirContext.forR4Cached();
  private static final LocalDate DOB = LocalDate.of(1980, 5, 15);
  private static final PdexClient.MemberAccess MEMBER =
      new PdexClient.MemberAccess("member.jwt", "member-1", "patient/*.rs");
  private static final MediaType FHIR_JSON = MediaType.valueOf("application/fhir+json");

  private MockRestServiceServer stub;
  private PdexClient client;

  @BeforeEach
  void setUp() {
    var builder = RestClient.builder().baseUrl(PAYER);
    stub = MockRestServiceServer.bindTo(builder).build();
    client =
        new PdexClient(
            builder.build(),
            new PayerApiProperties(
                PAYER,
                "clinic-api",
                "test+secret",
                "",
                Duration.ofSeconds(2),
                "praxis-health-plan"),
            FHIR);
  }

  @Test
  void authenticatesThePrivateGrantWithoutSendingADifferentMemberOrSystemToken() {
    stub.expect(requestTo(PAYER + "/oauth/token"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("Authorization", "Basic Y2xpbmljLWFwaTp0ZXN0JTJCc2VjcmV0"))
        .andExpect(
            content()
                .string(
                    "grant_type=urn%3Apraxis%3Aoauth%3Agrant-type%3Amember-access&member_id=PHP-10001&birth_date=1980-05-15"))
        .andRespond(
            withSuccess(
                """
          {"access_token":"member.jwt","scope":"patient/*.rs","patient":"member-1"}
          """,
                MediaType.APPLICATION_JSON));

    assertThat(client.exchange("PHP-10001", DOB)).contains(MEMBER);
    stub.verify();
  }

  @Test
  void absentMemberIsDifferentFromAnExchangeFailure() {
    stub.expect(requestTo(PAYER + "/oauth/token"))
        .andRespond(
            withBadRequest()
                .body("{\"error\":\"invalid_grant\"}")
                .contentType(MediaType.APPLICATION_JSON));
    stub.expect(requestTo(PAYER + "/oauth/token"))
        .andRespond(
            withBadRequest()
                .body("{\"error\":\"unauthorized_client\"}")
                .contentType(MediaType.APPLICATION_JSON));

    assertThat(client.exchange("PHP-10001", DOB)).isEmpty();
    assertThatThrownBy(() -> client.exchange("PHP-10001", DOB))
        .isInstanceOf(InsuranceUnavailableException.class);
    stub.verify();
  }

  @Test
  void rejectsMissingOrWrongScopedTokens() {
    stub.expect(requestTo(PAYER + "/oauth/token"))
        .andRespond(
            withSuccess(
                "{\"access_token\":\"system.jwt\",\"scope\":\"system/Coverage.r\"}",
                MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> client.exchange("PHP-10001", DOB))
        .isInstanceOf(InsuranceUnavailableException.class);
  }

  @Test
  void pagesFromTheConfiguredPayerEvenWhenTheLinkContainsAnotherHost() {
    Bundle first =
        searchPage(new ExplanationOfBenefit().setPatient(new Reference("Patient/member-1")));
    first
        .addLink()
        .setRelation("next")
        .setUrl("https://other.example/fhir/ExplanationOfBenefit?_offset=1");
    page("ExplanationOfBenefit", 0, first);
    page(
        "ExplanationOfBenefit",
        1,
        searchPage(new ExplanationOfBenefit().setPatient(new Reference("Patient/member-1"))));

    assertThat(client.benefits(MEMBER)).hasSize(2);
    stub.verify();
  }

  @Test
  void failsClosedIfThePayerReturnsAnotherMembersCoverage() {
    page(
        "Coverage",
        0,
        searchPage(new Coverage().setBeneficiary(new Reference("Patient/member-2"))));

    assertThatThrownBy(() -> client.coverages(MEMBER))
        .isInstanceOf(InsuranceUnavailableException.class);
    stub.verify();
  }

  @Test
  void rejectsWrongBundleTypesAndUnusableContinuationPages() {
    page("Coverage", 0, new Bundle().setType(Bundle.BundleType.COLLECTION));
    var blank = new Bundle().setType(Bundle.BundleType.SEARCHSET);
    blank.addLink().setRelation("next").setUrl("/fhir/Coverage?_offset=0");
    page("Coverage", 0, blank);

    assertThatThrownBy(() -> client.coverages(MEMBER))
        .isInstanceOf(InsuranceUnavailableException.class);
    assertThatThrownBy(() -> client.coverages(MEMBER))
        .isInstanceOf(InsuranceUnavailableException.class);
    stub.verify();
  }

  private static Bundle searchPage(Resource resource) {
    Bundle bundle = new Bundle().setType(Bundle.BundleType.SEARCHSET);
    bundle.addEntry().setResource(resource);
    return bundle;
  }

  private void page(String type, int offset, Bundle bundle) {
    stub.expect(
            requestTo(
                PAYER + "/fhir/" + type + "?patient=Patient/member-1&_count=50&_offset=" + offset))
        .andExpect(header("Authorization", "Bearer member.jwt"))
        .andRespond(withSuccess(FHIR.newJsonParser().encodeResourceToString(bundle), FHIR_JSON));
  }
}
