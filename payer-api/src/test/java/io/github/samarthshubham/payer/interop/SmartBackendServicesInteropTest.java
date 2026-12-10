package io.github.samarthshubham.payer.interop;

import static io.github.samarthshubham.payer.support.ClientAssertions.CLIENT_ID;
import static io.github.samarthshubham.payer.support.ClientAssertions.EC_KEY;
import static io.github.samarthshubham.payer.support.ClientAssertions.RSA_KEY;
import static io.github.samarthshubham.payer.support.ClientAssertions.claims;
import static io.github.samarthshubham.payer.support.ClientAssertions.sign;
import static org.assertj.core.api.Assertions.assertThat;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.JWK;
import io.github.samarthshubham.payer.support.ClientAssertions;
import io.github.samarthshubham.payer.support.TestAuth;
import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.hl7.fhir.r4.model.CapabilityStatement;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SmartBackendServicesInteropTest {

  private static final String JWT_BEARER = "urn:ietf:params:oauth:client-assertion-type:jwt-bearer";
  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static final FhirContext FHIR = FhirContext.forR4();

  @LocalServerPort private int port;

  @Autowired private ObjectMapper mapper;

  @MockitoBean private IGenericClient payerHapiClient;

  @DynamicPropertySource
  static void registerAsymmetricClient(DynamicPropertyRegistry registry) {
    registry.add("payer.auth.clients[0].client-id", () -> CLIENT_ID);
    registry.add("payer.auth.clients[0].scopes[0]", () -> "system/Questionnaire.r");
    registry.add("payer.auth.clients[0].jwks", () -> ClientAssertions.publicJwks(EC_KEY, RSA_KEY));
  }

  @Test
  void discoveryAdvertisesExactlyTheImplementedTokenEndpointAndMethods() throws Exception {
    HttpResponse<String> response = get("/fhir/.well-known/smart-configuration");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(type -> assertThat(type).startsWith("application/json"));
    JsonNode smart = mapper.readTree(response.body());
    assertThat(smart.path("token_endpoint").asText()).isEqualTo(TestAuth.TOKEN_URL.toString());
    assertThat(texts(smart.path("token_endpoint_auth_methods_supported")))
        .containsExactly("client_secret_basic", "client_secret_post", "private_key_jwt");
    assertThat(texts(smart.path("token_endpoint_auth_signing_alg_values_supported")))
        .containsExactly("ES384", "RS384");
    assertThat(texts(smart.path("capabilities")))
        .contains("client-confidential-symmetric", "client-confidential-asymmetric");
    assertThat(texts(smart.path("grant_types_supported"))).containsExactly("client_credentials");
    assertThat(smart.has("authorization_endpoint")).isFalse();
    assertThat(texts(smart.path("code_challenge_methods_supported"))).isEmpty();
  }

  @Test
  void capabilityStatementNamesSmartWithoutTheDeprecatedOAuthUris() throws IOException {
    String body = get("/fhir/metadata").body();
    CapabilityStatement metadata =
        FHIR.newJsonParser().parseResource(CapabilityStatement.class, body);

    var security = metadata.getRestFirstRep().getSecurity();
    assertThat(security.getServiceFirstRep().getCodingFirstRep().getCode())
        .isEqualTo("SMART-on-FHIR");
    assertThat(security.getExtension()).isEmpty();
    Path output = Path.of("target/fhir-out/capability/payer-capability-statement.json");
    Files.createDirectories(output.getParent());
    Files.writeString(
        output, FHIR.newJsonParser().setPrettyPrint(true).encodeResourceToString(metadata));
  }

  @Test
  void registeredClientExchangesASignedAssertionForASystemToken() throws Exception {
    for (JWK key : List.of(EC_KEY, RSA_KEY)) {
      HttpResponse<String> response = token(assertion(key), "client_credentials");

      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
      JsonNode token = mapper.readTree(response.body());
      assertThat(token.path("scope").asText()).isEqualTo("system/Questionnaire.r");
      assertThat(token.path("expires_in").asInt()).isEqualTo(300);
      assertThat(
              TestAuth.accessTokenDecoder()
                  .decode(token.path("access_token").asText())
                  .getClaimAsString("client_id"))
          .isEqualTo(CLIENT_ID);
    }
  }

  @Test
  void replayedOrMisdirectedAssertionsAreInvalidClient() throws Exception {
    String once = assertion(EC_KEY);
    assertThat(token(once, "client_credentials").statusCode()).isEqualTo(200);

    HttpResponse<String> replayed = token(once, "client_credentials");
    assertThat(replayed.statusCode()).isEqualTo(401);
    assertThat(mapper.readTree(replayed.body()).path("error").asText()).isEqualTo("invalid_client");

    String otherServer =
        sign(EC_KEY, claims(CLIENT_ID, "https://other.example/oauth/token", Instant.now()).build());
    assertThat(token(otherServer, "client_credentials").statusCode()).isEqualTo(401);
  }

  @Test
  void audienceIsTheConfiguredTokenUrlWhateverHostTheRequestNames() throws Exception {
    String forOtherServer =
        sign(
            EC_KEY,
            claims(CLIENT_ID, "http://other-as.example/oauth/token", Instant.now()).build());

    assertThat(rawTokenRequest("other-as.example", forOtherServer)).startsWith("HTTP/1.1 401");
    String forThisSocket =
        sign(EC_KEY, claims(CLIENT_ID, base() + "/oauth/token", Instant.now()).build());
    assertThat(token(forThisSocket, "client_credentials").statusCode()).isEqualTo(401);
  }

  @Test
  void unsupportedGrantTypeWithAValidAssertionIsABadRequest() throws Exception {
    HttpResponse<String> response = token(assertion(EC_KEY), "not_a_grant_type");

    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(mapper.readTree(response.body()).path("error").asText())
        .isEqualTo("unsupported_grant_type");
  }

  private String assertion(JWK key) {
    return sign(key, claims(CLIENT_ID, TestAuth.TOKEN_URL.toString(), Instant.now()).build());
  }

  private HttpResponse<String> token(String assertion, String grantType) throws Exception {
    Map<String, String> form = new LinkedHashMap<>();
    form.put("grant_type", grantType);
    form.put("scope", "system/Questionnaire.r");
    form.put("client_assertion_type", JWT_BEARER);
    form.put("client_assertion", assertion);
    String body =
        form.entrySet().stream()
            .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
            .collect(Collectors.joining("&"));
    return HTTP.send(
        HttpRequest.newBuilder(URI.create(base() + "/oauth/token"))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private String rawTokenRequest(String host, String assertion) throws IOException {
    String body =
        "grant_type=client_credentials&client_assertion_type="
            + URLEncoder.encode(JWT_BEARER, StandardCharsets.UTF_8)
            + "&client_assertion="
            + assertion;
    try (Socket socket = new Socket("localhost", port)) {
      socket
          .getOutputStream()
          .write(
              ("POST /oauth/token HTTP/1.1\r\nHost: "
                      + host
                      + "\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: "
                      + body.length()
                      + "\r\nConnection: close\r\n\r\n"
                      + body)
                  .getBytes(StandardCharsets.US_ASCII));
      return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private HttpResponse<String> get(String path) throws IOException {
    try {
      return HTTP.send(
          HttpRequest.newBuilder(URI.create(base() + path)).GET().build(),
          HttpResponse.BodyHandlers.ofString());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException(e);
    }
  }

  private static List<String> texts(JsonNode array) {
    return StreamSupport.stream(array.spliterator(), false).map(JsonNode::asText).toList();
  }

  private String base() {
    return "http://localhost:" + port;
  }
}
