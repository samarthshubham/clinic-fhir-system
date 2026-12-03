package io.github.samarthshubham.payer.interop;

import static io.github.samarthshubham.payer.support.GoldenFhir.fixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.samarthshubham.payer.service.AuditEventService;
import io.github.samarthshubham.payer.service.TokenService;
import io.github.samarthshubham.payer.support.TestAuth;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Group;
import org.hl7.fhir.r4.model.OrganizationAffiliation;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "payer.provider-access.clients.clinic-api.group-id=praxis-clinic-attribution",
      "payer.provider-access.clients.clinic-api.organization-id=praxis-clinic",
      "payer.provider-access.clients.partner.group-id=praxis-clinic-attribution",
      "payer.provider-access.clients.partner.organization-id=praxis-clinic"
    })
class ProviderAccessInteropTest {
  private static final String GROUP = "/fhir/Group/praxis-clinic-attribution";
  private static final List<String> SCOPES = List.of("system/Group.rs", "system/Patient.r");
  private static HttpServer server;
  private static volatile String kickoff;
  private static volatile String binaryLine;
  private static volatile boolean pending;
  private static volatile String fileUrl;
  private static volatile String fileType;
  private static final HttpClient HTTP = HttpClient.newHttpClient();

  @LocalServerPort private int port;
  @Autowired private TokenService tokens;
  @Autowired private ObjectMapper mapper;

  @MockitoBean(answers = org.mockito.Answers.RETURNS_DEEP_STUBS)
  private IGenericClient store;

  @MockitoBean private AuditEventService audit;
  private Group optedOut;

  @DynamicPropertySource
  static void hapi(DynamicPropertyRegistry properties) throws IOException {
    server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server.createContext("/fhir/", ProviderAccessInteropTest::storeRequest);
    server.start();
    properties.add("fhir.server.url", ProviderAccessInteropTest::upstream);
  }

  @AfterAll
  static void stopHapi() {
    server.stop(0);
  }

  @BeforeEach
  void setUp() {
    kickoff = null;
    pending = false;
    fileType = "Patient";
    fileUrl = upstream() + "/Binary/native-file";
    binaryLine = "{\"resourceType\":\"Patient\",\"id\":\"member-a\"}\n";
    var attribution = fixture(Group.class, "pdex/provider-attribution-group.json");
    attribution.addMember().setEntity(new Reference("Patient/member-b"));
    optedOut = fixture(Group.class, "pdex/provider-opt-out-group.json");
    doReturn(attribution).when(store).read(Group.class, attribution.getIdElement().getIdPart());
    doReturn(optedOut).when(store).read(Group.class, optedOut.getIdElement().getIdPart());
    var affiliation =
        fixture(OrganizationAffiliation.class, "plan-net/organization-affiliation.json");
    var affiliations = new Bundle();
    affiliations.addEntry().setResource(affiliation);
    when(store
            .search()
            .byUrl(
                "OrganizationAffiliation?active=true&participating-organization=Organization/praxis-clinic")
            .returnBundle(Bundle.class)
            .execute())
        .thenReturn(affiliations);
  }

  @Test
  void rejectsStaffUnregisteredClientsAndMemberTokensAndRestrictsGroupReads() throws Exception {
    assertThat(call("GET", "/fhir/metadata", null, null).body())
        .contains("StructureDefinition/pdex-provider-group", "StructureDefinition/atr-group");
    assertThat(call("GET", GROUP, null, null).statusCode()).isEqualTo(401);
    for (String bearer :
        List.of(
            tokens
                .issueStaffTokens(
                    TestAuth.user(io.github.samarthshubham.payer.security.Role.PAYER_ADMIN))
                .accessToken(),
            tokens.issueMemberToken("clinic-api", "member-a").accessToken(),
            token("unregistered", SCOPES))) {
      assertThat(call("GET", GROUP, bearer, null).statusCode()).isEqualTo(403);
      assertThat(call("GET", GROUP + "/$export", bearer, null).statusCode()).isEqualTo(403);
    }
    var auth = token("clinic-api", SCOPES);
    assertThat(call("GET", "/fhir/Group/provider-sharing-opt-outs", auth, null).statusCode())
        .isEqualTo(403);
    assertThat(call("GET", GROUP, auth, null).body())
        .contains("Patient/member-a")
        .doesNotContain("Patient/member-b");
    assertThat(call("GET", "/fhir/Group?identifier=praxis-clinic-attribution", auth, null).body())
        .contains("Patient/member-a")
        .doesNotContain("Patient/member-b");
    assertThat(
            mapper
                .readTree(call("GET", "/fhir/Group?characteristic=other", auth, null).body())
                .path("total")
                .asInt())
        .isZero();
    var noAffiliations = new Bundle();
    when(store.search().byUrl(any(String.class)).returnBundle(Bundle.class).execute())
        .thenReturn(noAffiliations);
    assertThat(call("GET", GROUP, auth, null).statusCode()).isEqualTo(403);
  }

  @Test
  void exportFreezesEligiblePatientSetAndRewritesOnlyAuthorizedLinks() throws Exception {
    var auth = token("clinic-api", SCOPES);
    var accepted =
        call(
            "POST",
            GROUP + "/$davinci-data-export",
            auth,
            """
        {"resourceType":"Parameters","parameter":[
          {"name":"_type","valueString":"Patient"},
          {"name":"patient","valueReference":{"reference":"Patient/member-a"}},
          {"name":"patient","valueReference":{"reference":"Patient/member-b"}}]}
        """);
    String status = location(accepted);
    assertThat(kickoff).contains("Patient/member-a").doesNotContain("Patient/member-b");
    pending = true;
    assertThat(call("GET", status, auth, null).statusCode()).isEqualTo(202);
    assertThat(call("GET", status, token("partner", SCOPES), null).statusCode()).isEqualTo(404);
    pending = false;
    var result = call("GET", status, auth, null);
    assertThat(result.statusCode()).isEqualTo(200);
    JsonNode manifest = mapper.readTree(result.body());
    assertThat(manifest.path("requiresAccessToken").asBoolean()).isTrue();
    String warning = manifest.path("error").get(0).path("url").asText();
    assertThat(call("GET", warning, auth, null).body())
        .contains("OperationOutcome", "requested patient references")
        .doesNotContain("member-b");
    assertThat(manifest.path("request").asText()).endsWith(GROUP + "/$davinci-data-export");
    String download = manifest.path("output").get(0).path("url").asText();
    assertThat(download).startsWith(base() + GROUP + "/$export-file").doesNotContain("native-file");
    var file = call("GET", download, auth, null);
    assertThat(file.statusCode()).isEqualTo(200);
    assertThat(file.body()).isEqualTo(binaryLine);
    assertThat(call("GET", download, token("partner", SCOPES), null).statusCode()).isEqualTo(404);
    assertThat(
            call("GET", download, token("clinic-api", List.of("system/Group.r")), null)
                .statusCode())
        .isEqualTo(403);
    optedOut.addMember().setEntity(new Reference("Patient/member-a"));
    assertThat(call("GET", status, auth, null).statusCode()).isEqualTo(403);
    assertThat(call("GET", download, auth, null).statusCode()).isEqualTo(403);
  }

  @Test
  void handlesEmptySubsetWithoutLaunchingAnUnboundedExport() throws Exception {
    var auth = token("clinic-api", SCOPES);
    String status =
        location(call("GET", GROUP + "/$export?patient=Patient%2Fmember-b", auth, null));
    assertThat(mapper.readTree(call("GET", status, auth, null).body()).path("output").isEmpty())
        .isTrue();
    assertThat(kickoff).isNull();
    assertThat(call("GET", GROUP + "/$export?_type=Coverage", auth, null).statusCode())
        .isEqualTo(403);
    assertThat(call("GET", GROUP + "/$export?_mdm=true", auth, null).statusCode()).isEqualTo(400);
    assertThat(kickoff).isNull();
  }

  @Test
  void rejectsUnexpectedFileLinksAndMalformedRows() throws Exception {
    var auth = token("clinic-api", SCOPES);
    String status = location(call("GET", GROUP + "/$export", auth, null));
    fileUrl = "https://example.invalid/fhir/Binary/native-file";
    assertThat(call("GET", status, auth, null).statusCode()).isEqualTo(502);
    fileUrl = upstream() + "/Binary/native-file";
    var result = call("GET", status, auth, null);
    String download = mapper.readTree(result.body()).path("output").get(0).path("url").asText();
    binaryLine = "{\"resourceType\":\"Patient\"}\n";
    assertThat(call("GET", download, auth, null).statusCode()).isEqualTo(502);
    binaryLine = "{\"resourceType\":\"Coverage\"}\n";
    assertThat(call("GET", download, auth, null).statusCode()).isEqualTo(502);
  }

  @Test
  void omitsCoverageForAnIneligibleBeneficiaryAndKeepsTheRestOfTheFile() throws Exception {
    fileType = "Coverage";
    var auth = token("clinic-api", List.of("system/Group.rs", "system/Coverage.r"));
    String status = location(call("GET", GROUP + "/$export?_type=Coverage", auth, null));
    var result = call("GET", status, auth, null);
    String download = mapper.readTree(result.body()).path("output").get(0).path("url").asText();
    String coverage =
        """
        {"resourceType":"Coverage","id":"%s","status":"active","subscriber":{"reference":"Patient/member-a"},"beneficiary":{"reference":"Patient/%s"},"payor":[{"reference":"Organization/praxis-clinic"}]}
        """;
    String eligibleCoverage = coverage.formatted("coverage-a", "member-a");
    binaryLine = coverage.formatted("coverage-b", "member-b") + eligibleCoverage;
    var file = call("GET", download, auth, null);
    assertThat(file.statusCode()).isEqualTo(200);
    assertThat(file.body()).isEqualTo(eligibleCoverage);
  }

  @Test
  void cancelsOnlyTheOriginatingClientsJob() throws Exception {
    var auth = token("clinic-api", SCOPES);
    String status = location(call("GET", GROUP + "/$export", auth, null));
    assertThat(call("DELETE", status, token("partner", SCOPES), null).statusCode()).isEqualTo(404);
    assertThat(call("DELETE", status, auth, null).statusCode()).isEqualTo(202);
    assertThat(call("GET", status, auth, null).statusCode()).isEqualTo(404);
  }

  private static String location(HttpResponse<String> response) {
    assertThat(response.statusCode()).withFailMessage(response.body()).isEqualTo(202);
    return response.headers().firstValue("Content-Location").orElseThrow();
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
      case "/fhir/$export-poll-status" -> {
        if ("DELETE".equals(exchange.getRequestMethod())) {
          exchange.sendResponseHeaders(202, -1);
        } else if (pending) {
          exchange.getResponseHeaders().set("Retry-After", "10");
          exchange.sendResponseHeaders(202, -1);
        } else {
          send(
              exchange,
              "application/json",
              """
              {"transactionTime":"2026-10-01T12:00:00Z","requiresAccessToken":false,
               "output":[{"type":"%s","url":"%s"}]}
              """
                  .formatted(fileType, fileUrl));
        }
      }
      case "/fhir/Binary/native-file" -> send(exchange, "application/fhir+ndjson", binaryLine);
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
