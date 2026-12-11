package io.github.samarthshubham.payer.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class CrdPropertiesTest {

  private static final URI JWKS = URI.create("https://ehr.example/cds-hooks/jwks.json");

  @Configuration
  @EnableConfigurationProperties(CrdProperties.class)
  static class CrdPropertiesOnly {}

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withInitializer(new ConfigDataApplicationContextInitializer())
          .withUserConfiguration(CrdPropertiesOnly.class);

  @Test
  void baseConfigurationTrustsNoCdsClients() {
    runner.run(
        context -> assertThat(context.getBean(CrdProperties.class).trustedClients()).isEmpty());
  }

  @Test
  void devProfileTrustsTheInfernoCrdClientByItsJwksUrl() {
    runner
        .withPropertyValues("spring.profiles.active=dev")
        .run(
            context -> {
              CrdProperties properties = context.getBean(CrdProperties.class);
              assertThat(properties.trustedClients())
                  .containsExactly(
                      new CrdProperties.TrustedClient(
                          "http://localhost:4567/custom/crd_server_v221",
                          URI.create("http://localhost:4567/custom/crd_server_v221/jwks.json")));
              assertThat(properties.serviceAudience("/cds-services/order-sign-crd"))
                  .isEqualTo("http://localhost:9095/cds-services/order-sign-crd");
            });
  }

  @Test
  void theAudienceIsTheConfiguredBaseUrlPlusTheServicePath() {
    assertThat(
            properties(URI.create("https://payer.example/"), trusted("https://ehr.example"))
                .serviceAudience("/cds-services/order-sign-crd"))
        .isEqualTo("https://payer.example/cds-services/order-sign-crd");
  }

  @Test
  void trustedClientsNeedAnAbsoluteServiceBaseUrl() {
    for (URI baseUrl : new URI[] {null, URI.create("/payer"), URI.create("ftp://payer.example")}) {
      assertThatThrownBy(() -> properties(baseUrl, trusted("https://ehr.example")))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("payer.crd.service-base-url");
    }
    assertThat(properties(null).trustedClients()).isEmpty();
  }

  @Test
  void aTrustedClientNeedsAnAbsoluteIssuerAndAnHttpJwksUrl() {
    assertThatThrownBy(() -> new CrdProperties.TrustedClient(null, JWKS))
        .hasMessageContaining("absolute URI");
    assertThatThrownBy(() -> new CrdProperties.TrustedClient("ehr", JWKS))
        .hasMessageContaining("absolute URI");
    assertThatThrownBy(() -> new CrdProperties.TrustedClient("https://ehr.example", null))
        .hasMessageContaining("jwks-uri");
    assertThatThrownBy(
            () ->
                new CrdProperties.TrustedClient(
                    "https://ehr.example", URI.create("file:///etc/jwks.json")))
        .hasMessageContaining("jwks-uri");
  }

  @Test
  void anIssuerIsRegisteredOnce() {
    assertThatThrownBy(
            () ->
                properties(
                    URI.create("https://payer.example"),
                    trusted("https://ehr.example"),
                    trusted("https://ehr.example")))
        .hasMessageContaining("issuer is listed twice");
  }

  @Test
  void findsATrustedClientByExactIssuer() {
    CrdProperties properties =
        properties(URI.create("https://payer.example"), trusted("https://ehr.example"));

    assertThat(properties.findTrustedClient("https://ehr.example")).isPresent();
    assertThat(properties.findTrustedClient("https://ehr.example/")).isEmpty();
    assertThat(properties.findTrustedClient(null)).isEmpty();
  }

  private static CrdProperties.TrustedClient trusted(String issuer) {
    return new CrdProperties.TrustedClient(issuer, JWKS);
  }

  private static CrdProperties properties(URI baseUrl, CrdProperties.TrustedClient... clients) {
    return new CrdProperties("Praxis Health Plan", List.of(), List.of(), baseUrl, List.of(clients));
  }
}
