package io.github.samarthshubham.payer.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.jwk.JWKSet;
import io.github.samarthshubham.payer.security.Role;
import io.github.samarthshubham.payer.support.ClientAssertions;
import io.github.samarthshubham.payer.support.TestAuth;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class AuthProfilesTest {

  @Configuration
  @EnableConfigurationProperties({AuthProperties.class, ProviderAccessProperties.class})
  static class AuthPropertiesOnly {}

  @Configuration
  @EnableConfigurationProperties(PasSubscriptionProperties.class)
  static class PasSubscriptionPropertiesOnly {}

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withInitializer(new ConfigDataApplicationContextInitializer())
          .withUserConfiguration(AuthPropertiesOnly.class);

  @Test
  void baseConfigurationShipsNoDemoAccountsOrClients() {
    runner.run(
        context -> {
          AuthProperties properties = context.getBean(AuthProperties.class);
          assertThat(properties.users()).isEmpty();
          assertThat(properties.clients()).isEmpty();
          assertThat(context.getBean(ProviderAccessProperties.class).clients()).isEmpty();
        });
  }

  @Test
  void devProfileProvidesOneStaffUserPerRoleAndRegistersClinicApi() {
    runner
        .withPropertyValues("spring.profiles.active=dev")
        .run(
            context -> {
              AuthProperties properties = context.getBean(AuthProperties.class);
              assertThat(properties.users())
                  .extracting(AuthProperties.User::role)
                  .containsExactlyInAnyOrder(Role.UM_REVIEWER, Role.PAYER_ADMIN);
              assertThat(properties.findClient("clinic-api").orElseThrow().scopes())
                  .containsExactly(
                      "system/Claim.c",
                      "system/Claim.r",
                      "system/Coverage.r",
                      "system/Questionnaire.r",
                      "system/Group.rs",
                      "system/Patient.r",
                      "system/Condition.r",
                      "system/Encounter.r",
                      "system/Observation.r",
                      "system/MedicationDispense.r",
                      "system/ExplanationOfBenefit.r");
              assertThat(context.getBean(ProviderAccessProperties.class).clients())
                  .containsOnlyKeys("clinic-api")
                  .containsEntry(
                      "clinic-api",
                      new ProviderAccessProperties.Registration(
                          "praxis-clinic", "praxis-clinic-attribution"));
            });
  }

  @Test
  void devProfileRegistersAPasClientThatManagesItsOwnSubscriptions() {
    runner
        .withPropertyValues("spring.profiles.active=dev")
        .withUserConfiguration(PasSubscriptionPropertiesOnly.class)
        .run(
            context -> {
              assertThat(
                      context
                          .getBean(AuthProperties.class)
                          .findClient("kestrel-pas-client")
                          .orElseThrow()
                          .scopes())
                  .containsExactly("system/Claim.c", "system/Claim.r", "system/Subscription.crud");
              PasSubscriptionProperties.Registration registration =
                  context
                      .getBean(PasSubscriptionProperties.class)
                      .registration("kestrel-pas-client")
                      .orElseThrow();
              assertThat(registration.filterValue())
                  .isEqualTo("http://hl7.org/fhir/sid/us-npi|1987654328");
              assertThat(registration.endpointPrefixes()).containsExactly("http://localhost:4567/");
            });
  }

  @Test
  void baseConfigurationRegistersNoPasSubscriptionClients() {
    runner
        .withUserConfiguration(PasSubscriptionPropertiesOnly.class)
        .run(
            context ->
                assertThat(context.getBean(PasSubscriptionProperties.class).clients()).isEmpty());
  }

  @Test
  void devProfileRegistersAnAsymmetricDtrClientWithPublicKeysOnly() {
    runner
        .withPropertyValues("spring.profiles.active=dev")
        .run(
            context -> {
              AuthProperties.Client client =
                  context
                      .getBean(AuthProperties.class)
                      .findClient("kestrel-dtr-client")
                      .orElseThrow();
              assertThat(client.asymmetric()).isTrue();
              assertThat(client.scopes()).containsExactly("system/Questionnaire.r");
              assertThat(client.publicKeys().getKeys())
                  .extracting(key -> key.getAlgorithm().getName())
                  .containsExactlyInAnyOrder("ES384", "RS384");
            });
  }

  @Test
  void clientNeedsExactlyOneAuthenticationMethod() {
    String jwks = ClientAssertions.publicJwks(ClientAssertions.EC_KEY);
    assertThatThrownBy(() -> client("hash", jwks, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("exactly one of client-secret-hash, jwks or jwks-uri");
    assertThatThrownBy(() -> client(null, jwks, URI.create("https://client.example/jwks.json")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> client(null, null, null)).isInstanceOf(IllegalArgumentException.class);
    assertThat(client(null, null, URI.create("https://client.example/jwks.json")).publicKeys())
        .isNull();
  }

  @Test
  void registeredJwksMustBeReadableAndHoldOnlyPublicKeys() {
    assertThatThrownBy(() -> client(null, "{", null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("unreadable jwks");
    assertThatThrownBy(() -> client(null, "{\"keys\":[]}", null))
        .hasMessageContaining("only public keys");
    assertThatThrownBy(
            () -> client(null, new JWKSet(ClientAssertions.EC_KEY).toString(false), null))
        .hasMessageContaining("only public keys");
  }

  private static AuthProperties.Client client(String secretHash, String jwks, URI jwksUri) {
    return new AuthProperties.Client(
        "kestrel-dtr-client", secretHash, List.of("system/Questionnaire.r"), false, jwks, jwksUri);
  }

  @Test
  void tokenUrlMustBeConfiguredAsAnAbsoluteUrl() {
    for (URI tokenUrl : new URI[] {null, URI.create("/oauth/token")}) {
      assertThatThrownBy(
              () ->
                  new AuthProperties("secret", "payer-api", null, null, null, null, null, tokenUrl))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("payer.auth.token-url");
    }
  }

  @Test
  void clientWithANonSystemScopeIsRejected() {
    assertThatThrownBy(
            () ->
                new AuthProperties(
                    "secret",
                    "payer-api",
                    null,
                    null,
                    null,
                    null,
                    List.of(
                        new AuthProperties.Client(
                            "clinic-api", "hash", List.of("patient/*.r"), false)),
                    TestAuth.TOKEN_URL))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("client 'clinic-api' has 'patient/*.r'");
  }
}
