package io.github.samarthshubham.payer.interop;

import static io.github.samarthshubham.payer.support.GoldenFhir.assertMatchesGolden;
import static io.github.samarthshubham.payer.support.GoldenFhir.fixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.samarthshubham.payer.service.AuditEventService;
import io.github.samarthshubham.payer.service.TokenService;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Consent;
import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Organization;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "payer.payer-to-payer.clients.northwind-mutual.payer-identifier-system="
          + PayerToPayerInteropTest.NORTHWIND_SYSTEM,
      "payer.payer-to-payer.clients.northwind-mutual.payer-identifier=NWM01"
    })
class PayerToPayerInteropTest {
  static final String NORTHWIND_SYSTEM = "http://northwind-mutual.example/fhir/identifier/payer-id";
  private static final String MATCH = "/fhir/Patient/$member-match";
  private static final String EXPORT = "/fhir/Patient/$export";
  private static final String MEMBER = "pm-ramon-10002";
  private static final String NORTHWIND = "northwind-mutual";
  private static final List<String> SCOPES = List.of("system/Patient.r", "system/Observation.r");
  private static final String OBSERVATION =
      """
      {"resourceType":"Observation","id":"%s","status":"final",%s"code":{"text":"A1c"},"subject":{"reference":"Patient/%s"}}
      """;
  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static HttpServer server;
  private static volatile String kickoff;
  private static volatile String binary;

  @LocalServerPort private int port;
  @Autowired private TokenService tokens;
  @Autowired private ObjectMapper mapper;
  @Autowired private FhirContext fhir;

  @MockitoBean(answers = org.mockito.Answers.RETURNS_DEEP_STUBS)
  private IGenericClient store;

  @MockitoBean private AuditEventService audit;
  @TestBean private Clock clock;

  static Clock clock() {
    return Clock.fixed(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC);
  }

  @DynamicPropertySource
  static void hapi(DynamicPropertyRegistry properties) throws IOException {
    server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server.createContext("/fhir/", PayerToPayerInteropTest::storeRequest);
    server.start();
    properties.add("fhir.server.url", PayerToPayerInteropTest::upstream);
  }

  @AfterAll
  static void stopHapi() {
    server.stop(0);
  }

  @BeforeEach
  void setUp() {
    kickoff = null;
    var northwind =
        new Organization()
            .addIdentifier(new Identifier().setSystem(NORTHWIND_SYSTEM).setValue("NWM01"));
    northwind.setId(NORTHWIND);
    stubSearch(
        "Organization?identifier=" + encode(NORTHWIND_SYSTEM + "|NWM01") + "&_count=2", northwind);
    var member =
        new Patient()
            .addIdentifier(
                new Identifier()
                    .setSystem("http://praxishealthplan.example/fhir/identifier/member-id")
                    .setValue("PHP-10002"))
            .setBirthDateElement(new org.hl7.fhir.r4.model.DateType("1958-09-30"))
            .setGender(AdministrativeGender.MALE);
    member.addName().setFamily("Castillo").addGiven("Ramon");
    member.setId(MEMBER);
    stubSearch(
        "Patient?identifier="
            + encode("http://praxishealthplan.example/fhir/identifier/member-id|PHP-10002")
            + "&_count=2&_total=accurate",
        member);
    stubConsents();
  }

  @Test
  void matchesTheGoldenRequestAndRecordsTheConsentForTheNewPayer() throws Exception {
    var response =
        call("POST", MATCH, token(NORTHWIND, SCOPES), fixtureJson("member-match-in.json"));

    assertThat(response.statusCode()).withFailMessage(response.body()).isEqualTo(200);
    var out = fhir.newJsonParser().parseResource(Parameters.class, response.body());
    out.setId((String) null);
    assertMatchesGolden(out, "pdex/member-match-out.json");

    ArgumentCaptor<IBaseResource> stored = ArgumentCaptor.forClass(IBaseResource.class);
    verify(store.update()).resource(stored.capture());
    var consent = (Consent) stored.getValue();
    assertThat(consent.getPatient().getReference()).isEqualTo("Patient/" + MEMBER);
    assertThat(consent.getMeta().getProfile()).isEmpty();
    assertThat(consent.getPerformerFirstRep().getReference()).isEqualTo("Patient/" + MEMBER);
    assertThat(consent.getProvision().getActor().get(1).getReference().getReference())
        .isEqualTo("Organization/" + NORTHWIND);
    verify(store.update().resource(consent))
        .conditionalByUrl("Consent?patient=Patient/" + MEMBER + "&actor=Organization/" + NORTHWIND);
  }

  @Test
  void refusesAMatchWithoutConsentOrWithAConsentForAnotherPayer() throws Exception {
    var withoutConsent =
        call(
            "POST",
            MATCH,
            token(NORTHWIND, SCOPES),
            fixtureJson("member-match-in-no-consent.json"));
    assertThat(withoutConsent.statusCode()).isEqualTo(422);
    assertThat(withoutConsent.body()).contains("OperationOutcome", "requires the member's Consent");

    var input = fixture(Parameters.class, "pdex/member-match-in.json");
    ((Consent) input.getParameter("Consent").getResource())
        .getProvision()
        .getActor()
        .get(1)
        .getReference()
        .getIdentifier()
        .setValue("ACME01");
    var otherRecipient = fhir.newJsonParser().encodeResourceToString(input);
    var refused = call("POST", MATCH, token(NORTHWIND, SCOPES), otherRecipient);
    assertThat(refused.statusCode()).isEqualTo(422);
    assertThat(refused.body()).contains("cannot be complied with").doesNotContain(MEMBER);

    var wrongBirthDate = fixtureJson("member-match-in.json").replace("1958-09-30", "1958-09-29");
    var noMatch = call("POST", MATCH, token(NORTHWIND, SCOPES), wrongBirthDate);
    assertThat(noMatch.statusCode()).isEqualTo(422);
    assertThat(noMatch.body()).contains("No unique member");
    verify(store, never()).update();
  }

  @Test
  void allowsOnlyRegisteredPayersWithPatientReadScope() throws Exception {
    String request = fixtureJson("member-match-in.json");
    assertThat(call("POST", MATCH, null, request).statusCode()).isEqualTo(401);
    for (String bearer :
        List.of(
            tokens.issueMemberToken("clinic-api", MEMBER).accessToken(),
            token("clinic-api", SCOPES),
            token(NORTHWIND, List.of("system/Observation.r")))) {
      var response = call("POST", MATCH, bearer, request);
      assertThat(response.statusCode()).isEqualTo(403);
      assertThat(response.body()).contains("OperationOutcome").doesNotContain(MEMBER);
      assertThat(call("POST", EXPORT, bearer, null).statusCode()).isEqualTo(403);
    }
    verify(store, never()).update();
  }

  @Test
  void aMatchGivesThePartnerNoPatientReadOrSearch() throws Exception {
    var match = call("POST", MATCH, token(NORTHWIND, SCOPES), fixtureJson("member-match-in.json"));
    assertThat(match.statusCode()).withFailMessage(match.body()).isEqualTo(200);

    for (String scope : List.of("system/Patient.r", "system/Patient.rs")) {
      String bearer = token(NORTHWIND, List.of(scope));
      for (String url :
          List.of(
              "/fhir/Patient?identifier=PHP-10002", "/fhir/Patient", "/fhir/Patient/" + MEMBER)) {
        var response = call("GET", url, bearer, null);
        assertThat(response.statusCode()).as("%s with %s", url, scope).isEqualTo(403);
        assertThat(response.body()).contains("OperationOutcome").doesNotContain("Castillo");
      }
    }
  }

  @Test
  void exportsOnlyTheConsentedMembersNonSensitiveRecords() throws Exception {
    var auth = token(NORTHWIND, SCOPES);
    var accepted =
        call(
            "POST",
            EXPORT,
            auth,
            """
            {"resourceType":"Parameters","parameter":[
              {"name":"_type","valueString":"Observation"},
              {"name":"exportType","valueString":"hl7.fhir.us.davinci-pdex#payertopayer"}]}
            """);
    assertThat(accepted.statusCode()).withFailMessage(accepted.body()).isEqualTo(202);
    assertThat(kickoff).contains("Patient/" + MEMBER).doesNotContain("Patient/member-other");
    String status = accepted.headers().firstValue("Content-Location").orElseThrow();
    assertThat(status).startsWith(base() + "/fhir/Patient/$export-status?job=");
    assertThat(call("GET", status, token("clinic-api", SCOPES), null).statusCode()).isEqualTo(403);

    var manifest = mapper.readTree(call("GET", status, auth, null).body());
    String download = manifest.path("output").get(0).path("url").asText();
    assertThat(download).startsWith(base() + "/fhir/Patient/$export-file");
    String visible = OBSERVATION.formatted("obs-a1c", "", MEMBER);
    binary =
        visible
            + OBSERVATION.formatted(
                "obs-restricted",
                "\"meta\":{\"security\":[{\"system\":\"http://terminology.hl7.org/CodeSystem/v3-Confidentiality\",\"code\":\"R\"}]},",
                MEMBER)
            + OBSERVATION.formatted("obs-other", "", "member-other");
    var file = call("GET", download, auth, null);
    assertThat(file.statusCode()).isEqualTo(200);
    assertThat(file.body()).isEqualTo(visible);

    stubSearch("Consent?status=active&actor=Organization/" + NORTHWIND + "&_count=200");
    assertThat(call("GET", status, auth, null).statusCode()).isEqualTo(403);
    assertThat(call("GET", download, auth, null).statusCode()).isEqualTo(403);
  }

  @Test
  void rejectsProviderExportTypesAndSynchronousKickoffs() throws Exception {
    var auth = token(NORTHWIND, SCOPES);
    assertThat(
            call(
                    "GET",
                    EXPORT + "?exportType=hl7.fhir.us.davinci-pdex%23provider-download",
                    auth,
                    null)
                .statusCode())
        .isEqualTo(400);
    var request =
        HttpRequest.newBuilder(URI.create(base() + EXPORT))
            .header("Authorization", "Bearer " + auth)
            .GET()
            .build();
    assertThat(HTTP.send(request, HttpResponse.BodyHandlers.ofString()).statusCode())
        .isEqualTo(400);
    assertThat(kickoff).isNull();
  }

  private void stubConsents() {
    var current = fixture(Parameters.class, "pdex/member-match-in.json");
    var consent = (Consent) current.getParameter("Consent").getResource();
    consent.setPatient(new Reference("Patient/" + MEMBER));
    consent
        .getProvision()
        .getActor()
        .get(1)
        .getReference()
        .setReference("Organization/" + NORTHWIND);
    var expired = consent.copy().setPatient(new Reference("Patient/member-other"));
    expired.getProvision().getPeriod().setEnd(java.sql.Date.valueOf("2026-11-30"));
    var otherPayer = consent.copy().setPatient(new Reference("Patient/member-other"));
    otherPayer.getProvision().getActor().get(1).getReference().setReference("Organization/acme");
    stubSearch(
        "Consent?status=active&actor=Organization/" + NORTHWIND + "&_count=200",
        consent,
        expired,
        otherPayer);
  }

  private void stubSearch(String url, org.hl7.fhir.r4.model.Resource... resources) {
    var bundle = new Bundle().setType(Bundle.BundleType.SEARCHSET).setTotal(resources.length);
    for (var resource : resources) {
      bundle.addEntry().setResource(resource);
    }
    when(store.search().byUrl(url).returnBundle(Bundle.class).execute()).thenReturn(bundle);
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private static String fixtureJson(String name) throws IOException {
    try (var in =
        PayerToPayerInteropTest.class.getResourceAsStream("/fixtures/davinci/pdex/" + name)) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private String token(String client, List<String> scopes) {
    return tokens.issueSystemToken(client, scopes).accessToken();
  }

  private String base() {
    return "http://localhost:" + port;
  }

  private HttpResponse<String> call(String method, String url, String bearer, String body)
      throws IOException, InterruptedException {
    var request =
        HttpRequest.newBuilder(URI.create(url.startsWith("/") ? base() + url : url))
            .header("Prefer", "respond-async")
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body));
    if (body != null) request.header("Content-Type", "application/fhir+json");
    if (bearer != null) request.header("Authorization", "Bearer " + bearer);
    return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private static String upstream() {
    return "http://localhost:" + server.getAddress().getPort() + "/fhir";
  }

  private static void storeRequest(HttpExchange exchange) throws IOException {
    switch (exchange.getRequestURI().getPath()) {
      case "/fhir/Patient/$export" -> {
        kickoff = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        exchange
            .getResponseHeaders()
            .set("Content-Location", upstream() + "/$export-poll-status?_jobId=native-job");
        exchange.sendResponseHeaders(202, -1);
      }
      case "/fhir/$export-poll-status" ->
          send(
              exchange,
              "application/json",
              """
              {"transactionTime":"2026-12-01T12:00:00Z","requiresAccessToken":false,
               "output":[{"type":"Observation","url":"%s"}]}
              """
                  .formatted(upstream() + "/Binary/native-file"));
      case "/fhir/Binary/native-file" -> send(exchange, "application/fhir+ndjson", binary);
      default -> exchange.sendResponseHeaders(404, -1);
    }
    exchange.close();
  }

  private static void send(HttpExchange exchange, String contentType, String body)
      throws IOException {
    byte[] data = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", contentType);
    exchange.sendResponseHeaders(200, data.length);
    exchange.getResponseBody().write(data);
  }
}
