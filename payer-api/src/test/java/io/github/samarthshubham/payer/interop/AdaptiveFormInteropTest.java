package io.github.samarthshubham.payer.interop;

import static io.github.samarthshubham.payer.support.GoldenFhir.fixture;
import static org.assertj.core.api.Assertions.assertThat;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import io.github.samarthshubham.payer.service.TokenService;
import io.github.samarthshubham.payer.support.FhirClientStub;
import io.github.samarthshubham.payer.support.HomeOxygenForm;
import io.github.samarthshubham.payer.support.TestAuth;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemComponent;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.UriType;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.convention.TestBean;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdaptiveFormInteropTest {

  private static final FhirClientStub PAYER_HAPI = new FhirClientStub();
  private static final FhirContext FHIR = FhirContext.forR4Cached();
  private static final String EXPAND = "/ValueSet/$expand";

  @TestBean private IGenericClient fhirClient;

  @LocalServerPort private int port;

  @Autowired private TokenService tokenService;

  private final HttpClient http = HttpClient.newHttpClient();

  static IGenericClient fhirClient() {
    return PAYER_HAPI.client();
  }

  @BeforeEach
  void storeTheForm() {
    PAYER_HAPI.reset();
    HomeOxygenForm.store(PAYER_HAPI);
  }

  @Test
  void packagedFormIsStartedAtItsAdaptiveEndpoint() throws Exception {
    Parameters input = fixture(Parameters.class, "dtr/questionnaire-package-input.json");
    Coverage coverage = (Coverage) input.getParameter("coverage").getResource().copy();
    PAYER_HAPI.givenSearchResult(Coverage.class, FhirClientStub.bundleOf(coverage));
    Parameters request = new Parameters();
    request.addParameter().setName("coverage").setResource(coverage);
    request.addParameter().setName("questionnaire").setValue(new CanonicalType(HomeOxygenForm.URL));

    Parameters output =
        parse(
            Parameters.class,
            post("/Questionnaire/$questionnaire-package", request, systemToken()));

    Bundle bundle = (Bundle) output.getParameter("packagebundle").getResource();
    Questionnaire adaptive = (Questionnaire) bundle.getEntry().get(0).getResource();
    QuestionnaireResponse empty = (QuestionnaireResponse) bundle.getEntry().get(1).getResource();
    String endpoint =
        adaptive
            .getExtensionByUrl(
                "http://hl7.org/fhir/uv/sdc/StructureDefinition/sdc-questionnaire-questionnaireAdaptive")
            .getValue()
            .primitiveValue();
    assertThat(endpoint).isEqualTo(base());

    QuestionnaireResponse started =
        parse(
            QuestionnaireResponse.class,
            post("/Questionnaire/$next-question", empty, systemToken()));
    assertThat(sections(started)).containsExactly("qualifying-test");
  }

  @Test
  void nextQuestionTakesParametersOrABareResponse() throws Exception {
    List<String> expected =
        List.of("qualifying-test", "exertional-test", "borderline-result", "prescription");

    assertThat(sections(nextQuestion(fixture(Parameters.class, "dtr/next-question-input.json"))))
        .isEqualTo(expected);
    assertThat(sections(nextQuestion(HomeOxygenForm.answeredFirstSection()))).isEqualTo(expected);
  }

  @Test
  void invalidAnswersAreABadRequestWithAnIssuePerProblem() throws Exception {
    QuestionnaireResponse response = HomeOxygenForm.answeredFirstSection();
    response.getItemFirstRep().getItem().removeFirst();

    HttpResponse<String> refused = post("/Questionnaire/$next-question", response, systemToken());

    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(diagnostics(refused)).isEqualTo("Question oxygen-indication needs an answer");
  }

  @Test
  void nextQuestionForAnUnknownQuestionnaireIsNotFound() throws Exception {
    QuestionnaireResponse response = HomeOxygenForm.answeredFirstSection();
    HomeOxygenForm.form(response).getDerivedFrom().getFirst().setValue("http://example.org/q");

    HttpResponse<String> refused = post("/Questionnaire/$next-question", response, systemToken());

    assertThat(refused.statusCode()).isEqualTo(404);
    assertThat(diagnostics(refused)).contains("http://example.org/q");
  }

  @Test
  void nextQuestionWithoutAResponseIsABadRequest() throws Exception {
    HttpResponse<String> refused =
        post("/Questionnaire/$next-question", new Parameters(), systemToken());

    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(diagnostics(refused)).contains("questionnaire-response");
  }

  @Test
  void expandReturnsTheCodesForPostAndGet() throws Exception {
    Parameters input = new Parameters();
    input
        .addParameter()
        .setName("url")
        .setValue(new UriType(HomeOxygenForm.INDICATIONS + "|1.0.0"));

    ValueSet posted = parse(ValueSet.class, post(EXPAND, input, systemToken()));
    ValueSet filtered =
        parse(
            ValueSet.class,
            get(EXPAND + "?url=" + HomeOxygenForm.INDICATIONS + "&filter=cystic", systemToken()));

    assertThat(posted.getExpansion().getContains()).hasSize(5);
    assertThat(filtered.getExpansion().getContains())
        .extracting(ValueSet.ValueSetExpansionContainsComponent::getCode)
        .containsExactly("190905008");
  }

  @Test
  void expandNeedsAKnownUrl() throws Exception {
    assertThat(get(EXPAND + "?url=http://example.org/vs", systemToken()).statusCode())
        .isEqualTo(404);
    assertThat(get(EXPAND, systemToken()).statusCode()).isEqualTo(400);
  }

  @Test
  void onlySystemTokensWithTheQuestionnaireScopeAreAllowed() throws Exception {
    String member = tokenService.issueMemberToken(TestAuth.CLIENT_ID, "member-a").accessToken();
    String otherScope =
        tokenService.issueSystemToken(TestAuth.CLIENT_ID, List.of("system/Claim.r")).accessToken();
    String valueSetScope =
        tokenService
            .issueSystemToken(TestAuth.CLIENT_ID, List.of("system/ValueSet.r"))
            .accessToken();
    String expand = EXPAND + "?url=" + HomeOxygenForm.INDICATIONS;
    QuestionnaireResponse response = HomeOxygenForm.answeredFirstSection();

    for (String token : List.of(member, otherScope, valueSetScope)) {
      assertThat(post("/Questionnaire/$next-question", response, token).statusCode())
          .isEqualTo(403);
      assertThat(get(expand, token).statusCode()).isEqualTo(403);
    }
    assertThat(get(expand, "").statusCode()).isEqualTo(401);
  }

  private QuestionnaireResponse nextQuestion(Resource body) throws Exception {
    return parse(
        QuestionnaireResponse.class, post("/Questionnaire/$next-question", body, systemToken()));
  }

  private String systemToken() {
    return tokenService
        .issueSystemToken(TestAuth.CLIENT_ID, List.of("system/Questionnaire.r"))
        .accessToken();
  }

  private String base() {
    return "http://localhost:" + port + "/fhir";
  }

  private HttpResponse<String> post(String path, Resource body, String token)
      throws IOException, InterruptedException {
    return send(
        request(path, token)
            .header("Content-Type", "application/fhir+json")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    FHIR.newJsonParser().encodeResourceToString(body))));
  }

  private HttpResponse<String> get(String path, String token)
      throws IOException, InterruptedException {
    return send(request(path, token));
  }

  private HttpRequest.Builder request(String path, String token) {
    HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base() + path));
    return token.isEmpty() ? request : request.header("Authorization", "Bearer " + token);
  }

  private HttpResponse<String> send(HttpRequest.Builder request)
      throws IOException, InterruptedException {
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private static <T extends Resource> T parse(Class<T> type, HttpResponse<String> response) {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return FHIR.newJsonParser().parseResource(type, response.body());
  }

  private static String diagnostics(HttpResponse<String> response) {
    return FHIR.newJsonParser()
        .parseResource(OperationOutcome.class, response.body())
        .getIssueFirstRep()
        .getDiagnostics();
  }

  private static List<String> sections(QuestionnaireResponse response) {
    return HomeOxygenForm.form(response).getItem().stream()
        .map(QuestionnaireItemComponent::getLinkId)
        .toList();
  }
}
