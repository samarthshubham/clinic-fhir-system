package io.github.samarthshubham.payer.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jose.util.ResourceRetriever;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.io.IOException;
import java.net.URI;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Verifies one-time JWTs signed with a registered asymmetric key (SMART client assertions and CDS
 * Hooks client JWTs). Keys come only from the registered JWK Set or the registered JWKS URL, and
 * each {@code jti} is accepted once per issuer until its {@code exp}. A {@link Trust} without a
 * subject leaves {@code sub} unchecked.
 */
@Component
public class SignedJwtVerifier {

  public static final Duration MAX_LIFETIME = Duration.ofMinutes(5);
  public static final List<String> ALGORITHMS = List.of("ES384", "RS384");

  private static final int JWKS_TIMEOUT_MILLIS = 2000;
  private static final int JWKS_SIZE_LIMIT_BYTES = 64 * 1024;
  private static final int MIN_RSA_KEY_BITS = 2048;

  private final Clock clock;
  private final ResourceRetriever jwksRetriever;
  private final Map<String, Instant> usedTokenIds = new ConcurrentHashMap<>();

  public SignedJwtVerifier(Clock clock) {
    this.clock = clock;
    DefaultResourceRetriever retriever =
        new DefaultResourceRetriever(
            JWKS_TIMEOUT_MILLIS, JWKS_TIMEOUT_MILLIS, JWKS_SIZE_LIMIT_BYTES, false);
    retriever.setHeaders(Map.of("Accept", List.of("application/json")));
    this.jwksRetriever = retriever;
  }

  public record Trust(
      String issuer, String subject, String audience, JWKSet registeredKeys, URI jwksUrl) {

    public Trust {
      if ((registeredKeys == null) == (jwksUrl == null)) {
        throw new IllegalArgumentException("Exactly one of a JWK Set or a JWKS URL is trusted");
      }
    }
  }

  public static String unverifiedIssuer(String token) {
    try {
      return SignedJWT.parse(token).getJWTClaimsSet().getIssuer();
    } catch (ParseException e) {
      return null;
    }
  }

  public JWTClaimsSet verify(String token, Trust trust) {
    SignedJWT jwt = parse(token);
    JWSHeader header = jwt.getHeader();
    if (!ALGORITHMS.contains(header.getAlgorithm().getName())) {
      throw new InvalidSignedJwtException("unsupported alg " + header.getAlgorithm());
    }
    if (!JOSEObjectType.JWT.equals(header.getType())) {
      throw new InvalidSignedJwtException("typ is not JWT");
    }
    if (header.getKeyID() == null || header.getKeyID().isBlank()) {
      throw new InvalidSignedJwtException("kid is missing");
    }
    if (header.getJWKURL() != null && !header.getJWKURL().equals(trust.jwksUrl())) {
      throw new InvalidSignedJwtException("jku is not the registered JWKS URL");
    }
    JWK key = signingKey(keys(trust), header);
    try {
      if (!jwt.verify(verifierFor(key))) {
        throw new InvalidSignedJwtException("signature does not verify");
      }
    } catch (JOSEException e) {
      throw new InvalidSignedJwtException("signature cannot be verified");
    }
    JWTClaimsSet claims = claims(jwt);
    checkClaims(claims, trust);
    return claims;
  }

  private static SignedJWT parse(String token) {
    try {
      return SignedJWT.parse(token);
    } catch (ParseException e) {
      throw new InvalidSignedJwtException("not a signed JWT");
    }
  }

  private static JWTClaimsSet claims(SignedJWT jwt) {
    try {
      return jwt.getJWTClaimsSet();
    } catch (ParseException e) {
      throw new InvalidSignedJwtException("claims are not JSON");
    }
  }

  private JWKSet keys(Trust trust) {
    if (trust.registeredKeys() != null) {
      return trust.registeredKeys();
    }
    try {
      return JWKSet.parse(jwksRetriever.retrieveResource(trust.jwksUrl().toURL()).getContent());
    } catch (IOException | ParseException | IllegalArgumentException e) {
      throw new InvalidSignedJwtException("registered JWKS URL cannot be read");
    }
  }

  private static JWK signingKey(JWKSet keys, JWSHeader header) {
    JWSAlgorithm algorithm = header.getAlgorithm();
    List<JWK> matches =
        keys.getKeys().stream()
            .filter(key -> header.getKeyID().equals(key.getKeyID()))
            .filter(key -> key.getKeyUse() == null || KeyUse.SIGNATURE.equals(key.getKeyUse()))
            .filter(key -> key.getAlgorithm() == null || algorithm.equals(key.getAlgorithm()))
            .filter(key -> fitsAlgorithm(key, algorithm))
            .toList();
    if (matches.size() != 1) {
      throw new InvalidSignedJwtException(matches.size() + " registered keys match the kid");
    }
    return matches.getFirst();
  }

  private static boolean fitsAlgorithm(JWK key, JWSAlgorithm algorithm) {
    if (JWSAlgorithm.ES384.equals(algorithm)) {
      return key instanceof ECKey ec && Curve.P_384.equals(ec.getCurve());
    }
    return key instanceof RSAKey rsa && rsa.size() >= MIN_RSA_KEY_BITS;
  }

  private static JWSVerifier verifierFor(JWK key) throws JOSEException {
    return key instanceof ECKey ec
        ? new ECDSAVerifier(ec.toPublicJWK())
        : new RSASSAVerifier(((RSAKey) key).toPublicJWK());
  }

  private void checkClaims(JWTClaimsSet claims, Trust trust) {
    if (!Objects.equals(trust.issuer(), claims.getIssuer())
        || (trust.subject() != null && !trust.subject().equals(claims.getSubject()))) {
      throw new InvalidSignedJwtException("iss or sub is not the registered client");
    }
    if (claims.getAudience() == null || !claims.getAudience().contains(trust.audience())) {
      throw new InvalidSignedJwtException("aud is not this endpoint");
    }
    Instant now = clock.instant();
    Date expiry = claims.getExpirationTime();
    if (expiry == null
        || !expiry.toInstant().isAfter(now)
        || expiry.toInstant().isAfter(now.plus(MAX_LIFETIME))) {
      throw new InvalidSignedJwtException("exp is missing, past or too far ahead");
    }
    if (claims.getNotBeforeTime() != null && claims.getNotBeforeTime().toInstant().isAfter(now)) {
      throw new InvalidSignedJwtException("nbf is in the future");
    }
    String tokenId = claims.getJWTID();
    if (tokenId == null || tokenId.isBlank()) {
      throw new InvalidSignedJwtException("jti is missing");
    }
    usedTokenIds.values().removeIf(until -> !until.isAfter(now));
    if (usedTokenIds.putIfAbsent(claims.getIssuer() + "\n" + tokenId, expiry.toInstant()) != null) {
      throw new InvalidSignedJwtException("jti was already used");
    }
  }

  public static class InvalidSignedJwtException extends RuntimeException {
    public InvalidSignedJwtException(String reason) {
      super(reason);
    }
  }
}
