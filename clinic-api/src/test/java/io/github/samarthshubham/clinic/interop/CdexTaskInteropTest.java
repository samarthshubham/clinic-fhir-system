package io.github.samarthshubham.clinic.interop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import io.github.samarthshubham.clinic.service.pas.CdexTaskService;
import io.github.samarthshubham.clinic.service.pas.CdexTaskService.StoredTask;
import io.github.samarthshubham.clinic.support.FhirClientStub;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "clinic.auth.jwt-secret=demo-clinic-test-signing-key-0123456789",
      "clinic.payer.client-secret=demo-clinic-test-client-secret",
      "clinic.cdex.system-secret=" + CdexTaskInteropTest.SECRET
    })
class CdexTaskInteropTest {

  static final String SECRET = "local-cdex-test-signing-key-0123456789";
  private static final FhirContext FHIR = FhirContext.forR4Cached();
  private final HttpClient client = HttpClient.newHttpClient();

  @LocalServerPort private int port;
  @MockitoBean private CdexTaskService tasks;
  @MockitoBean private CdexAudit audit;
  @TestBean private IGenericClient fhirClient;

  static IGenericClient fhirClient() {
    return new FhirClientStub().client();
  }

  @Test
  void createsATaskWithFhirLocationAndAuditsIt() throws Exception {
    when(tasks.receive(any())).thenReturn(new StoredTask("Task/cdx-4827/_history/1", true));
    var result = send("POST", "/fhir/Task", properToken(), "{\"resourceType\":\"Task\"}");
    assertThat(result.statusCode()).isEqualTo(201);
    assertThat(result.headers().firstValue("Location")).contains("Task/cdx-4827/_history/1");
    verify(audit, timeout(1000)).record(true, 201, "Task/cdx-4827/_history/1");
  }

  @Test
  void answersAReplayWithTheStoredLocation() throws Exception {
    when(tasks.receive(any())).thenReturn(new StoredTask("Task/cdx-4827", false));
    var result = send("POST", "/fhir/Task", properToken(), "{\"resourceType\":\"Task\"}");
    assertThat(result.statusCode()).isEqualTo(200);
    assertThat(result.headers().firstValue("Location")).contains("Task/cdx-4827");
  }

  @Test
  void requiresAnAuthenticatedBearerAndUsesFhirErrors() throws Exception {
    assertError(send("POST", "/fhir/Task", null, "{}"), 401);
    assertError(send("POST", "/fhir/Task", "bad-signature", "{}"), 401);
    verify(audit, timeout(1000).atLeastOnce()).record(false, 401, null);
  }

  @ParameterizedTest
  @CsvSource({
    "system/Task.r,clinic-api,payer-api,403",
    "patient/Task.c,clinic-api,payer-api,403",
    "system/Task.c,payer-api,payer-api,403",
    "system/Task.c,clinic-api,reviewer,403",
    "system/Task.c,clinic-api,payer-api,201"
  })
  void requiresSystemTaskCreateAuthority(String scope, String audience, String clientId, int status)
      throws Exception {
    when(tasks.receive(any())).thenReturn(new StoredTask("Task/cdx-4827", true));
    var result =
        send("POST", "/fhir/Task", token(scope, audience, clientId), "{\"resourceType\":\"Task\"}");
    if (status == 201) {
      assertThat(result.statusCode()).isEqualTo(status);
    } else {
      assertError(result, status);
    }
  }

  @Test
  void confinesTheCredentialToTheTaskCreateInteraction() throws Exception {
    assertError(send("GET", "/fhir/Task", properToken(), ""), 403);
    assertError(send("POST", "/fhir/Observation", properToken(), "{}"), 403);
    assertThat(send("GET", "/api/alerts", properToken(), "").statusCode()).isEqualTo(401);
  }

  @Test
  void rejectsMalformedInputAndRedactsStorageErrors() throws Exception {
    assertError(send("POST", "/fhir/Task", properToken(), "{"), 400);
    assertError(send("POST", "/fhir/Task", properToken(), ""), 400);
    when(tasks.receive(any())).thenThrow(new InternalErrorException("internal address"));
    var result = send("POST", "/fhir/Task", properToken(), "{\"resourceType\":\"Task\"}");
    assertError(result, 503);
    assertThat(result.body()).doesNotContain("internal address");
  }

  private static void assertError(HttpResponse<String> result, int expected) {
    assertThat(result.statusCode()).isEqualTo(expected);
    assertThat(result.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("application/fhir+json");
    assertThat(FHIR.newJsonParser().parseResource(OperationOutcome.class, result.body()).hasIssue())
        .isTrue();
  }

  private HttpResponse<String> send(String verb, String path, String token, String body)
      throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/fhir+json")
            .method(verb, HttpRequest.BodyPublishers.ofString(body));
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private static String properToken() {
    return token("system/Task.c", "clinic-api", "payer-api");
  }

  private static String token(String scope, String audience, String clientId) {
    var now = Instant.now();
    var claims =
        JwtClaimsSet.builder()
            .issuer("payer-api")
            .subject("payer-api")
            .audience(List.of(audience))
            .issuedAt(now)
            .expiresAt(now.plusSeconds(120))
            .claim("token_type", "access")
            .claim("client_id", clientId)
            .claim("scope", scope)
            .build();
    return new NimbusJwtEncoder(new ImmutableSecret<>(SECRET.getBytes(StandardCharsets.UTF_8)))
        .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
        .getTokenValue();
  }
}
