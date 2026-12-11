package io.github.samarthshubham.payer.cdshooks;

import com.nimbusds.jwt.JWTClaimsSet;
import io.github.samarthshubham.payer.config.CrdProperties;
import io.github.samarthshubham.payer.config.JwtConfig;
import io.github.samarthshubham.payer.security.SignedJwtVerifier;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Authenticates CDS Hooks calls by bearer issuer: a JWT from a registered trusted CDS client is
 * verified against that client's JWKS URL with the called service URL as the audience; any other
 * bearer goes to the payer's own token decoder.
 */
public final class CdsClientAuthentication
    implements AuthenticationManagerResolver<HttpServletRequest> {

  public static final String TRUSTED_CDS_CLIENT = "TRUSTED_CDS_CLIENT";

  private static final Logger log = LoggerFactory.getLogger(CdsClientAuthentication.class);

  private final CrdProperties crdProperties;
  private final SignedJwtVerifier verifier;
  private final AuthenticationManager payerTokens;

  public CdsClientAuthentication(
      CrdProperties crdProperties, SignedJwtVerifier verifier, AuthenticationManager payerTokens) {
    this.crdProperties = crdProperties;
    this.verifier = verifier;
    this.payerTokens = payerTokens;
  }

  @Override
  public AuthenticationManager resolve(HttpServletRequest request) {
    String audience =
        crdProperties.trustedClients().isEmpty()
            ? null
            : crdProperties.serviceAudience(request.getRequestURI());
    return authentication ->
        authenticate((BearerTokenAuthenticationToken) authentication, audience);
  }

  private Authentication authenticate(BearerTokenAuthenticationToken bearer, String audience) {
    String token = bearer.getToken();
    Optional<CrdProperties.TrustedClient> client =
        crdProperties.findTrustedClient(SignedJwtVerifier.unverifiedIssuer(token));
    if (client.isEmpty()) {
      return payerTokens.authenticate(bearer);
    }
    String issuer = client.get().issuer();
    JWTClaimsSet claims;
    try {
      claims =
          verifier.verify(
              token,
              new SignedJwtVerifier.Trust(issuer, null, audience, null, client.get().jwksUri()));
    } catch (SignedJwtVerifier.InvalidSignedJwtException e) {
      log.info("CDS Hooks JWT from '{}' rejected: {}", issuer, e.getMessage());
      throw new InvalidBearerTokenException("The CDS client JWT is not valid");
    }
    Jwt jwt =
        Jwt.withTokenValue(token)
            .header("typ", "JWT")
            .issuer(issuer)
            .audience(claims.getAudience())
            .expiresAt(claims.getExpirationTime().toInstant())
            .jti(claims.getJWTID())
            .claim(JwtConfig.CLIENT_ID_CLAIM, issuer)
            .build();
    return new JwtAuthenticationToken(
        jwt, List.of(new SimpleGrantedAuthority(TRUSTED_CDS_CLIENT)), issuer);
  }
}
