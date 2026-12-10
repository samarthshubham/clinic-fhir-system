package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.support.ClientAssertions.EC_KEY;
import static io.github.samarthshubham.payer.support.ClientAssertions.claims;
import static io.github.samarthshubham.payer.support.ClientAssertions.sign;
import static io.github.samarthshubham.payer.support.TestAuth.CLIENT_ID;
import static io.github.samarthshubham.payer.support.TestAuth.CLIENT_SECRET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import io.github.samarthshubham.payer.config.AuthProperties;
import io.github.samarthshubham.payer.exception.OAuthException;
import io.github.samarthshubham.payer.security.SignedJwtVerifier;
import io.github.samarthshubham.payer.support.ClientAssertions;
import io.github.samarthshubham.payer.support.TestAuth;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class ClientCredentialsServiceTest {

  private static final String TOKEN_URL = TestAuth.TOKEN_URL.toString();
  private static final String ASSERTING_CLIENT = ClientAssertions.CLIENT_ID;

  private final AuthProperties properties = TestAuth.properties();
  private final ClientCredentialsService service =
      new ClientCredentialsService(
          properties,
          new BCryptPasswordEncoder(),
          TestAuth.tokenService(properties),
          new SignedJwtVerifier(Clock.systemUTC()));

  @Test
  void noScopeRequestedGrantsEveryRegisteredScope() {
    assertThat(
            service
                .issueToken("client_credentials", secret(CLIENT_ID, CLIENT_SECRET), null)
                .scope())
        .isEqualTo("system/Claim.c system/Coverage.r system/Questionnaire.r");
  }

  @Test
  void requestedSubsetIsGranted() {
    assertThat(
            service
                .issueToken(
                    "client_credentials", secret(CLIENT_ID, CLIENT_SECRET), " system/Claim.c ")
                .scope())
        .isEqualTo("system/Claim.c");
  }

  @Test
  void unregisteredScopeIsRejected() {
    assertOAuthError(
        () ->
            service.issueToken(
                "client_credentials",
                secret(CLIENT_ID, CLIENT_SECRET),
                "system/Claim.c system/*.cruds"),
        HttpStatus.BAD_REQUEST,
        "invalid_scope");
  }

  @Test
  void wrongSecretUnknownClientAndMissingSecretAreInvalidClient() {
    assertOAuthError(
        () -> service.issueToken("client_credentials", secret(CLIENT_ID, "wrong"), null),
        HttpStatus.UNAUTHORIZED,
        "invalid_client");
    assertOAuthError(
        () -> service.issueToken("client_credentials", secret("someone-else", CLIENT_SECRET), null),
        HttpStatus.UNAUTHORIZED,
        "invalid_client");
    assertOAuthError(
        () -> service.issueToken("client_credentials", secret(CLIENT_ID, null), null),
        HttpStatus.UNAUTHORIZED,
        "invalid_client");
  }

  @Test
  void grantTypeMustBeClientCredentials() {
    assertOAuthError(
        () -> service.issueToken(null, secret(CLIENT_ID, CLIENT_SECRET), null),
        HttpStatus.BAD_REQUEST,
        "invalid_request");
    assertOAuthError(
        () -> service.issueToken("password", secret(CLIENT_ID, CLIENT_SECRET), null),
        HttpStatus.BAD_REQUEST,
        "unsupported_grant_type");
  }

  @Test
  void unknownClientStillPaysForAPasswordCheck() {
    BCryptPasswordEncoder encoder = spy(new BCryptPasswordEncoder(4));
    ClientCredentialsService timedService =
        new ClientCredentialsService(
            properties,
            encoder,
            TestAuth.tokenService(properties),
            new SignedJwtVerifier(Clock.systemUTC()));

    assertOAuthError(
        () -> timedService.issueToken("client_credentials", secret("someone-else", "guess"), null),
        HttpStatus.UNAUTHORIZED,
        "invalid_client");
    verify(encoder).matches(eq("guess"), anyString());
  }

  @Test
  void registeredAsymmetricClientGetsATokenForASignedAssertion() {
    var response =
        assertionService()
            .issueToken(
                "client_credentials",
                assertion(
                    null, sign(EC_KEY, claims(ASSERTING_CLIENT, TOKEN_URL, Instant.now()).build())),
                "system/Questionnaire.r");

    assertThat(response.scope()).isEqualTo("system/Questionnaire.r");
  }

  @Test
  void assertionMustComeFromARegisteredAsymmetricClient() {
    ClientCredentialsService service = assertionService();
    String signed = sign(EC_KEY, claims(ASSERTING_CLIENT, TOKEN_URL, Instant.now()).build());

    assertOAuthError(
        () -> service.issueToken("client_credentials", assertion(CLIENT_ID, signed), null),
        HttpStatus.UNAUTHORIZED,
        "invalid_client");
    assertOAuthError(
        () ->
            service.issueToken(
                "client_credentials",
                assertion(null, sign(EC_KEY, claims(CLIENT_ID, TOKEN_URL, Instant.now()).build())),
                null),
        HttpStatus.UNAUTHORIZED,
        "invalid_client");
    assertOAuthError(
        () -> service.issueToken("client_credentials", assertion(null, "not-a-jwt"), null),
        HttpStatus.UNAUTHORIZED,
        "invalid_client");
    assertOAuthError(
        () ->
            service.issueToken(
                "client_credentials",
                assertion(
                    ASSERTING_CLIENT,
                    sign(
                        EC_KEY,
                        claims(ASSERTING_CLIENT, "https://other.example/token", Instant.now())
                            .build())),
                null),
        HttpStatus.UNAUTHORIZED,
        "invalid_client");
  }

  @Test
  void asymmetricClientCannotUseASecret() {
    assertOAuthError(
        () ->
            assertionService()
                .issueToken("client_credentials", secret(ASSERTING_CLIENT, "anything"), null),
        HttpStatus.UNAUTHORIZED,
        "invalid_client");
  }

  private static ClientCredentialsService assertionService() {
    AuthProperties base = TestAuth.properties();
    List<AuthProperties.Client> clients = new ArrayList<>(base.clients());
    clients.add(
        new AuthProperties.Client(
            ASSERTING_CLIENT,
            null,
            List.of("system/Questionnaire.r"),
            false,
            ClientAssertions.publicJwks(EC_KEY),
            null));
    AuthProperties properties =
        new AuthProperties(
            base.jwtSecret(),
            base.issuer(),
            base.accessTokenTtl(),
            base.refreshTokenTtl(),
            base.clientTokenTtl(),
            base.users(),
            clients,
            base.tokenUrl());
    return new ClientCredentialsService(
        properties,
        new BCryptPasswordEncoder(4),
        TestAuth.tokenService(properties),
        new SignedJwtVerifier(Clock.systemUTC()));
  }

  private static ClientAuthentication assertion(String clientId, String signed) {
    return new ClientAuthentication.Assertion(clientId, signed);
  }

  private static ClientAuthentication secret(String clientId, String secret) {
    return new ClientAuthentication.Secret(clientId, secret);
  }

  private static void assertOAuthError(Runnable call, HttpStatus status, String error) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            OAuthException.class,
            e -> {
              assertThat(e.status()).isEqualTo(status);
              assertThat(e.error()).isEqualTo(error);
            });
  }
}
