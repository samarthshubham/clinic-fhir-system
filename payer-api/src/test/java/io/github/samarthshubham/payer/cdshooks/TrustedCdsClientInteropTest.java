package io.github.samarthshubham.payer.cdshooks;

import static io.github.samarthshubham.payer.cdshooks.CdsHooksInteropTest.fixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.samarthshubham.payer.service.TokenService;
import io.github.samarthshubham.payer.support.ClientAssertions;
import io.github.samarthshubham.payer.support.FhirClientStub;
import io.github.samarthshubham.payer.support.MemberFixtures;
import io.github.samarthshubham.payer.support.TestAuth;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import org.hl7.fhir.r4.model.AuditEvent;
import org.hl7.fhir.r4.model.Coverage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TrustedCdsClientInteropTest.PayerHapi.class)
class TrustedCdsClientInteropTest {

  static final Instant NOW = Instant.parse("2026-11-11T09:30:00Z");
  static final String ISSUER = "https://ehr.marlowe-clinic.example/cds-hooks";
  static final String SERVICE_BASE_URL = "https://payer.example";
  static final String ORDER_SIGN = "/cds-services/order-sign-crd";

  private static final ECKey EC_KEY = ClientAssertions.generateEc("crd-client-es384");
  private static final RSAKey RSA_KEY = ClientAssertions.generateRsa("crd-client-rs384");
  private static final FhirClientStub PAYER_HAPI = new FhirClientStub();
  private static final AtomicInteger UNTRUSTED_JWKS_READS = new AtomicInteger();
  private static final HttpServer JWKS_SERVER = startJwksServer();

  private final HttpClient http = HttpClient.newHttpClient();
  private final ObjectMapper objectMapper = new ObjectMapper();

  @LocalServerPort private int port;

  @Autowired private TokenService tokenService;

  @TestConfiguration
  static class PayerHapi {

    @Bean
    @Primary
    IGenericClient stubPayerHapiClient() {
      return PAYER_HAPI.client();
    }

    @Bean
    @Primary
    Clock fixedClock() {
      return Clock.fixed(NOW, ZoneOffset.UTC);
    }
  }

  @DynamicPropertySource
  static void registerTheTrustedClient(DynamicPropertyRegistry registry) {
    registry.add("payer.crd.service-base-url", () -> SERVICE_BASE_URL);
    registry.add("payer.crd.trusted-clients[0].issuer", () -> ISSUER);
    registry.add("payer.crd.trusted-clients[0].jwks-uri", () -> jwksUrl("/jwks.json"));
  }

  @AfterAll
  static void stopJwksServer() {
    JWKS_SERVER.stop(0);
  }

  @BeforeEach
  void givenAnActivePayerCoverage() {
    Coverage coverage =
        MemberFixtures.coverage(
            "payer-coverage", "member-1", Coverage.CoverageStatus.ACTIVE, "2025-11-11", null);
    coverage
        .addIdentifier()
        .setSystem("http://praxishealthplan.example/fhir/identifier/member-id")
        .setValue("PHP-10005");
    PAYER_HAPI.givenSearchResult(Coverage.class, FhirClientStub.bundleOf(coverage));
  }

  @Test
  void es384AndRs384ClientJwtsGetTheGoldenOrderSignResponse() throws Exception {
    JsonNode golden = objectMapper.readTree(fixture("order-sign-response-pa-needed.json"));

    for (JWK key : new JWK[] {EC_KEY, RSA_KEY}) {
      HttpResponse<String> response = post(sign(key, valid().build()));

      assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
      assertThat(objectMapper.readTree(response.body())).isEqualTo(golden);
    }
  }

  @Test
  void theSmartBearerRouteStillWorksNextToTrustedClients() throws Exception {
    String token =
        tokenService.issueSystemToken(TestAuth.CLIENT_ID, TestAuth.CLIENT_SCOPES).accessToken();

    HttpResponse<String> response = post(token);

    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(objectMapper.readTree(response.body()))
        .isEqualTo(objectMapper.readTree(fixture("order-sign-response-pa-needed.json")));
  }

  @Test
  void anAcceptedCallIsAuditedWithTheClientIssuer() throws Exception {
    assertThat(post(sign(EC_KEY, valid().build())).statusCode()).isEqualTo(200);

    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () ->
                assertThat(PAYER_HAPI.created(AuditEvent.class))
                    .anySatisfy(
                        event -> {
                          assertThat(event.getOutcome()).isEqualTo(AuditEvent.AuditEventOutcome._0);
                          assertThat(event.getAgentFirstRep().getWho().getIdentifier().getValue())
                              .isEqualTo(ISSUER);
                        }));
  }

  @Test
  void aSignatureFromAnotherKeyIsRejected() throws Exception {
    ECKey impostor = ClientAssertions.generateEc(EC_KEY.getKeyID());

    assertUnauthorized(post(sign(impostor, valid().build())));
  }

  @Test
  void aSymmetricallySignedJwtIsRejected() throws Exception {
    SignedJWT hs256 =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.HS256)
                .type(JOSEObjectType.JWT)
                .keyID(EC_KEY.getKeyID())
                .build(),
            valid().build());
    hs256.sign(new MACSigner(TestAuth.SECRET));

    assertUnauthorized(post(hs256.serialize()));
  }

  @Test
  void theAudienceMustBeExactlyTheCalledServiceAtTheConfiguredBaseUrl() throws Exception {
    assertUnauthorized(
        post(sign(EC_KEY, valid().audience(SERVICE_BASE_URL + "/cds-services/order-select-crd"))));
    assertUnauthorized(
        post(sign(EC_KEY, valid().audience("http://localhost:" + port + ORDER_SIGN))));
    assertUnauthorized(post(sign(EC_KEY, valid().audience(SERVICE_BASE_URL + "/cds-services"))));
  }

  @Test
  void anExpiredMissingOrTooDistantExpiryIsRejected() throws Exception {
    assertUnauthorized(post(sign(EC_KEY, valid().expirationTime(Date.from(NOW)))));
    assertUnauthorized(post(sign(EC_KEY, valid().expirationTime(null))));
    assertUnauthorized(
        post(sign(EC_KEY, valid().expirationTime(Date.from(NOW.plus(Duration.ofHours(1)))))));
  }

  @Test
  void aReplayedOrMissingTokenIdIsRejected() throws Exception {
    String token = sign(EC_KEY, valid().build());
    assertThat(post(token).statusCode()).isEqualTo(200);

    assertUnauthorized(post(token));
    assertUnauthorized(post(sign(EC_KEY, valid().jwtID(null))));
  }

  @Test
  void keysComeOnlyFromTheRegisteredJwksUrl() throws Exception {
    int before = UNTRUSTED_JWKS_READS.get();
    String elsewhere =
        ClientAssertions.sign(
            EC_KEY,
            valid().build(),
            header -> header.jwkURL(URI.create(jwksUrl("/untrusted-jwks.json"))));

    assertUnauthorized(post(elsewhere));
    assertThat(UNTRUSTED_JWKS_READS.get()).isEqualTo(before);

    String registered =
        ClientAssertions.sign(
            EC_KEY, valid().build(), header -> header.jwkURL(URI.create(jwksUrl("/jwks.json"))));
    assertThat(post(registered).statusCode()).isEqualTo(200);
  }

  @Test
  void aJwtFromAnUnregisteredIssuerIsRejected() throws Exception {
    assertUnauthorized(post(sign(EC_KEY, valid().issuer("https://ehr.example/other"))));
  }

  @Test
  void aTrustedClientJwtOpensOnlyTheCdsHooks() throws Exception {
    for (String path : new String[] {"/fhir/Coverage", "/api/members?name=Rivera"}) {
      HttpResponse<String> response =
          http.send(
              HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                  .header("Authorization", "Bearer " + sign(EC_KEY, valid().build()))
                  .GET()
                  .build(),
              HttpResponse.BodyHandlers.ofString());

      assertThat(response.statusCode()).as(path).isEqualTo(401);
    }
  }

  private static JWTClaimsSet.Builder valid() {
    return new JWTClaimsSet.Builder()
        .issuer(ISSUER)
        .audience(SERVICE_BASE_URL + ORDER_SIGN)
        .issueTime(Date.from(NOW))
        .expirationTime(Date.from(NOW.plusSeconds(240)))
        .jwtID(UUID.randomUUID().toString());
  }

  private static String sign(JWK key, JWTClaimsSet claims) {
    return ClientAssertions.sign(key, claims, UnaryOperator.identity());
  }

  private static String sign(JWK key, JWTClaimsSet.Builder claims) {
    return sign(key, claims.build());
  }

  private HttpResponse<String> post(String token) throws IOException, InterruptedException {
    return http.send(
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + ORDER_SIGN))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + token)
            .POST(HttpRequest.BodyPublishers.ofString(fixture("order-sign-request.json")))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private void assertUnauthorized(HttpResponse<String> response) throws IOException {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(401);
    assertThat(response.headers().firstValue("WWW-Authenticate"))
        .hasValue("Bearer error=\"invalid_token\"");
    assertThat(objectMapper.readTree(response.body()).path("resourceType").asText())
        .isEqualTo("OperationOutcome");
  }

  private static String jwksUrl(String path) {
    return "http://127.0.0.1:" + JWKS_SERVER.getAddress().getPort() + path;
  }

  private static HttpServer startJwksServer() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/jwks.json",
          exchange -> respond(exchange, ClientAssertions.publicJwks(EC_KEY, RSA_KEY)));
      server.createContext(
          "/untrusted-jwks.json",
          exchange -> {
            UNTRUSTED_JWKS_READS.incrementAndGet();
            respond(exchange, ClientAssertions.publicJwks(EC_KEY));
          });
      server.start();
      return server;
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void respond(HttpExchange exchange, String body) throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(200, bytes.length);
    exchange.getResponseBody().write(bytes);
    exchange.close();
  }
}
