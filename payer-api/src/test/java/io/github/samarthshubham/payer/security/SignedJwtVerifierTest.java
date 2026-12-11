package io.github.samarthshubham.payer.security;

import static io.github.samarthshubham.payer.support.ClientAssertions.CLIENT_ID;
import static io.github.samarthshubham.payer.support.ClientAssertions.EC_KEY;
import static io.github.samarthshubham.payer.support.ClientAssertions.RSA_KEY;
import static io.github.samarthshubham.payer.support.ClientAssertions.claims;
import static io.github.samarthshubham.payer.support.ClientAssertions.sign;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.PlainHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import io.github.samarthshubham.payer.security.SignedJwtVerifier.InvalidSignedJwtException;
import io.github.samarthshubham.payer.security.SignedJwtVerifier.Trust;
import io.github.samarthshubham.payer.support.ClientAssertions;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SignedJwtVerifierTest {

  private static final String TOKEN_URL = "https://payer.example/oauth/token";
  private static final Instant NOW = Instant.parse("2026-12-10T04:00:00Z");

  private final SignedJwtVerifier verifier =
      new SignedJwtVerifier(Clock.fixed(NOW, ZoneOffset.UTC));
  private final Trust inlineKeys =
      new Trust(
          CLIENT_ID,
          CLIENT_ID,
          TOKEN_URL,
          new JWKSet(List.of(EC_KEY.toPublicJWK(), RSA_KEY.toPublicJWK())),
          null);
  private HttpServer jwksServer;

  @AfterEach
  void stopJwksServer() {
    if (jwksServer != null) {
      jwksServer.stop(0);
    }
  }

  @Test
  void acceptsEs384AndRs384AssertionsSignedWithRegisteredKeys() {
    assertThat(verifier.verify(sign(EC_KEY, valid().build()), inlineKeys).getIssuer())
        .isEqualTo(CLIENT_ID);
    assertThat(verifier.verify(sign(RSA_KEY, valid().build()), inlineKeys).getSubject())
        .isEqualTo(CLIENT_ID);
  }

  @Test
  void aTokenIdIsAcceptedOnlyOnce() {
    String assertion = sign(EC_KEY, valid().build());
    verifier.verify(assertion, inlineKeys);

    assertRejected(assertion, inlineKeys, "jti was already used");
  }

  @Test
  void aTokenIdCanBeReusedAfterItsAssertionExpired() {
    AtomicReference<Instant> now = new AtomicReference<>(NOW);
    SignedJwtVerifier later = new SignedJwtVerifier(movingClock(now));
    JWTClaimsSet first = valid().jwtID("dtr-jti-1").build();
    later.verify(sign(EC_KEY, first), inlineKeys);

    now.set(NOW.plusSeconds(300));
    JWTClaimsSet second =
        claims(CLIENT_ID, TOKEN_URL, now.get())
            .jwtID("dtr-jti-1")
            .expirationTime(Date.from(now.get().plusSeconds(60)))
            .build();

    assertThat(later.verify(sign(EC_KEY, second), inlineKeys).getJWTID()).isEqualTo("dtr-jti-1");
  }

  @Test
  void claimsMustNameTheClientThisEndpointAndAShortLifetime() {
    assertRejected(sign(EC_KEY, valid().issuer("someone-else").build()), "iss or sub");
    assertRejected(sign(EC_KEY, valid().subject("someone-else").build()), "iss or sub");
    assertRejected(
        sign(EC_KEY, valid().audience("https://other.example/oauth/token").build()), "aud");
    assertRejected(sign(EC_KEY, valid().audience((String) null).build()), "aud");
    assertRejected(sign(EC_KEY, valid().expirationTime(null).build()), "exp");
    assertRejected(sign(EC_KEY, valid().expirationTime(Date.from(NOW)).build()), "exp");
    assertRejected(
        sign(EC_KEY, valid().expirationTime(Date.from(NOW.plusSeconds(301))).build()), "exp");
    assertRejected(
        sign(EC_KEY, valid().notBeforeTime(Date.from(NOW.plusSeconds(60))).build()), "nbf");
    assertRejected(sign(EC_KEY, valid().jwtID(null).build()), "jti is missing");
    assertRejected(sign(EC_KEY, valid().jwtID(" ").build()), "jti is missing");
  }

  @Test
  void aTrustWithoutSubjectChecksTheIssuerButNotSub() {
    Trust issuerOnly = new Trust(CLIENT_ID, null, TOKEN_URL, inlineKeys.registeredKeys(), null);

    assertThat(verifier.verify(sign(EC_KEY, valid().subject(null).build()), issuerOnly).getIssuer())
        .isEqualTo(CLIENT_ID);
    assertThat(
            verifier
                .verify(sign(EC_KEY, valid().subject("ehr-user").build()), issuerOnly)
                .getSubject())
        .isEqualTo("ehr-user");
    assertRejected(
        sign(EC_KEY, valid().issuer("someone-else").subject(null).build()), issuerOnly, "iss");
  }

  @Test
  void headerMustUseASupportedAlgorithmAndTheRegisteredKeyIdAndUrl() {
    assertRejected(sign(EC_KEY, valid().build(), header -> header.type(null)), "typ");
    assertRejected(
        sign(EC_KEY, valid().build(), header -> header.type(new JOSEObjectType("at+jwt"))), "typ");
    assertRejected(sign(EC_KEY, valid().build(), header -> header.keyID(null)), "kid is missing");
    assertRejected(
        sign(EC_KEY, valid().build(), header -> header.keyID("unknown")), "0 registered");
    assertRejected(
        sign(
            EC_KEY,
            valid().build(),
            header -> header.jwkURL(URI.create("https://attacker.example/jwks.json"))),
        "jku");
    assertRejected(
        new PlainHeader().toBase64URL() + "." + valid().build().toPayload().toBase64URL() + ".",
        inlineKeys,
        "not a signed JWT");
    assertRejected("not-a-jwt", inlineKeys, "not a signed JWT");
  }

  @Test
  void rejectsAlgorithmsOutsideEs384AndRs384() {
    var rs256 =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256)
                .type(JOSEObjectType.JWT)
                .keyID(RSA_KEY.getKeyID())
                .build(),
            valid().build());
    try {
      rs256.sign(new RSASSASigner(RSA_KEY));
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }

    assertRejected(rs256.serialize(), inlineKeys, "unsupported alg");
  }

  @Test
  void aSignatureFromAnotherKeyWithTheSameKeyIdFails() {
    var impostor = ClientAssertions.generateEc(EC_KEY.getKeyID());

    assertRejected(sign(impostor, valid().build()), "signature");
  }

  @Test
  void keysAreFetchedOnlyFromTheRegisteredJwksUrl() throws IOException {
    URI jwksUrl = serveJwks(ClientAssertions.publicJwks(EC_KEY));
    Trust byUrl = new Trust(CLIENT_ID, CLIENT_ID, TOKEN_URL, null, jwksUrl);

    assertThat(verifier.verify(sign(EC_KEY, valid().build()), byUrl).getIssuer())
        .isEqualTo(CLIENT_ID);
    assertThat(
            verifier
                .verify(sign(EC_KEY, valid().build(), header -> header.jwkURL(jwksUrl)), byUrl)
                .getIssuer())
        .isEqualTo(CLIENT_ID);
    assertRejected(
        sign(EC_KEY, valid().build(), header -> header.jwkURL(URI.create("http://other.example"))),
        byUrl,
        "jku");
  }

  @Test
  void anUnreadableJwksUrlFailsVerification() throws IOException {
    URI jwksUrl = serveJwks("not json");

    assertRejected(
        sign(EC_KEY, valid().build()),
        new Trust(CLIENT_ID, CLIENT_ID, TOKEN_URL, null, jwksUrl),
        "cannot be read");
  }

  @Test
  void trustNeedsExactlyOneKeySource() {
    assertThatThrownBy(() -> new Trust(CLIENT_ID, CLIENT_ID, TOKEN_URL, null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new Trust(
                    CLIENT_ID,
                    CLIENT_ID,
                    TOKEN_URL,
                    new JWKSet(),
                    URI.create("https://client.example/jwks.json")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void unverifiedIssuerReadsTheIssuerOrNothing() {
    assertThat(SignedJwtVerifier.unverifiedIssuer(sign(EC_KEY, valid().build())))
        .isEqualTo(CLIENT_ID);
    assertThat(SignedJwtVerifier.unverifiedIssuer("not-a-jwt")).isNull();
  }

  private JWTClaimsSet.Builder valid() {
    return claims(CLIENT_ID, TOKEN_URL, NOW);
  }

  private void assertRejected(String assertion, String reason) {
    assertRejected(assertion, inlineKeys, reason);
  }

  private void assertRejected(String assertion, Trust trust, String reason) {
    assertThatThrownBy(() -> verifier.verify(assertion, trust))
        .isInstanceOf(InvalidSignedJwtException.class)
        .hasMessageContaining(reason);
  }

  private URI serveJwks(String body) throws IOException {
    jwksServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    jwksServer.createContext(
        "/jwks.json",
        exchange -> {
          byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    jwksServer.start();
    return URI.create("http://127.0.0.1:" + jwksServer.getAddress().getPort() + "/jwks.json");
  }

  private static Clock movingClock(AtomicReference<Instant> now) {
    return new Clock() {
      @Override
      public ZoneId getZone() {
        return ZoneOffset.UTC;
      }

      @Override
      public Clock withZone(ZoneId zone) {
        return this;
      }

      @Override
      public Instant instant() {
        return now.get();
      }
    };
  }
}
