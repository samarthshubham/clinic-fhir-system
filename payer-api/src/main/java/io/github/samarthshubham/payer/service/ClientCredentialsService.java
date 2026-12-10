package io.github.samarthshubham.payer.service;

import io.github.samarthshubham.payer.config.AuthProperties;
import io.github.samarthshubham.payer.dto.OAuthTokenResponse;
import io.github.samarthshubham.payer.exception.OAuthException;
import io.github.samarthshubham.payer.security.SignedJwtVerifier;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class ClientCredentialsService {

  public static final String CLIENT_CREDENTIALS = "client_credentials";

  private static final Logger log = LoggerFactory.getLogger(ClientCredentialsService.class);

  private final AuthProperties authProperties;
  private final PasswordEncoder passwordEncoder;
  private final TokenService tokenService;
  private final SignedJwtVerifier jwtVerifier;
  private final String unknownClientHash;

  public ClientCredentialsService(
      AuthProperties authProperties,
      PasswordEncoder passwordEncoder,
      TokenService tokenService,
      SignedJwtVerifier jwtVerifier) {
    this.authProperties = authProperties;
    this.passwordEncoder = passwordEncoder;
    this.tokenService = tokenService;
    this.jwtVerifier = jwtVerifier;
    this.unknownClientHash = passwordEncoder.encode("unknown-client");
  }

  public OAuthTokenResponse issueToken(
      String grantType, ClientAuthentication authentication, String requestedScope) {
    if (grantType == null || grantType.isBlank()) {
      throw OAuthException.invalidRequest("grant_type is required");
    }
    if (!CLIENT_CREDENTIALS.equals(grantType)) {
      throw OAuthException.unsupportedGrantType();
    }
    AuthProperties.Client client = authenticateClient(authentication);
    return tokenService.issueSystemToken(client.clientId(), grantedScopes(client, requestedScope));
  }

  AuthProperties.Client authenticateClient(ClientAuthentication authentication) {
    return switch (authentication) {
      case ClientAuthentication.Secret secret -> authenticateSecret(secret);
      case ClientAuthentication.Assertion assertion -> authenticateAssertion(assertion);
    };
  }

  private AuthProperties.Client authenticateSecret(ClientAuthentication.Secret credentials) {
    Optional<AuthProperties.Client> registered =
        authProperties.findClient(credentials.clientId()).filter(found -> !found.asymmetric());
    String hash = registered.map(AuthProperties.Client::clientSecretHash).orElse(unknownClientHash);
    boolean secretMatches =
        credentials.secret() != null && passwordEncoder.matches(credentials.secret(), hash);
    return registered.filter(found -> secretMatches).orElseThrow(OAuthException::invalidClient);
  }

  private AuthProperties.Client authenticateAssertion(ClientAuthentication.Assertion credentials) {
    String issuer = SignedJwtVerifier.unverifiedIssuer(credentials.assertion());
    if (issuer == null
        || (credentials.clientId() != null && !credentials.clientId().equals(issuer))) {
      throw OAuthException.invalidClient();
    }
    AuthProperties.Client client =
        authProperties
            .findClient(issuer)
            .filter(AuthProperties.Client::asymmetric)
            .orElseThrow(OAuthException::invalidClient);
    try {
      jwtVerifier.verify(
          credentials.assertion(),
          new SignedJwtVerifier.Trust(
              issuer,
              issuer,
              authProperties.tokenUrl().toString(),
              client.publicKeys(),
              client.jwksUri()));
    } catch (SignedJwtVerifier.InvalidSignedJwtException e) {
      log.info("Client assertion from '{}' rejected: {}", issuer, e.getMessage());
      throw OAuthException.invalidClient();
    }
    return client;
  }

  private static List<String> grantedScopes(AuthProperties.Client client, String requestedScope) {
    if (requestedScope == null || requestedScope.isBlank()) {
      return client.scopes();
    }
    List<String> requested = Arrays.stream(requestedScope.trim().split("\\s+")).distinct().toList();
    List<String> notRegistered =
        requested.stream().filter(scope -> !client.scopes().contains(scope)).toList();
    if (!notRegistered.isEmpty()) {
      throw OAuthException.invalidScope(
          "Scope not registered for this client: " + String.join(" ", notRegistered));
    }
    return requested;
  }
}
