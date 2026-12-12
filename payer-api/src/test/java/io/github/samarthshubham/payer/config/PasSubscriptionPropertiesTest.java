package io.github.samarthshubham.payer.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PasSubscriptionPropertiesTest {

  private static final String NPI = "http://hl7.org/fhir/sid/us-npi";

  private static PasSubscriptionProperties.Registration registration(String... prefixes) {
    return new PasSubscriptionProperties.Registration(NPI, "1987654328", List.of(prefixes));
  }

  @Test
  void anUnconfiguredServerRegistersNobodyAndRetriesOnTheDefaultSchedule() {
    PasSubscriptionProperties properties = new PasSubscriptionProperties(null, null);

    assertThat(properties.clients()).isEmpty();
    assertThat(properties.registration("clinic-api")).isEmpty();
    assertThat(properties.registration(null)).isEmpty();
    assertThat(properties.deliveryDelays()).hasSize(5).first().isEqualTo(Duration.ofSeconds(1));
  }

  @Test
  void aRegisteredClientHasAFilterValueMadeOfItsOrganizationIdentifier() {
    PasSubscriptionProperties properties =
        new PasSubscriptionProperties(
            Map.of("kestrel-pas-client", registration("http://localhost:4567/")),
            List.of(Duration.ZERO));

    assertThat(properties.registration("kestrel-pas-client").orElseThrow().filterValue())
        .isEqualTo(NPI + "|1987654328");
    assertThat(properties.deliveryDelays()).containsExactly(Duration.ZERO);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://localhost:4567/custom/suite/notify",
        "http://localhost:4567/",
      })
  void endpointsUnderARegisteredPrefixAreAllowed(String endpoint) {
    assertThat(registration("http://localhost:4567/").allows(URI.create(endpoint))).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://localhost:4568/notify",
        "http://localhost:4567.example.org/notify",
        "http://localhost:4567@example.org/notify",
        "http://user:secret@localhost:4567/notify",
        "https://localhost:4567/notify",
        "ftp://localhost:4567/notify",
        "http://localhost:4567/../admin",
        "http://localhost:4567/custom/%2e%2e/../admin",
        "http://localhost:4567/notify#fragment",
        "http://127.0.0.1:4567/notify",
        "/notify",
        "mailto:someone@example.org",
      })
  void otherDestinationsAreRefused(String endpoint) {
    assertThat(registration("http://localhost:4567/").allows(URI.create(endpoint))).isFalse();
  }

  @Test
  void aMissingEndpointIsRefused() {
    assertThat(registration("http://localhost:4567/").allows(null)).isFalse();
  }

  @Test
  void aRegistrationNeedsAnOrganizationIdentifier() {
    assertThatThrownBy(
            () ->
                new PasSubscriptionProperties.Registration(
                    NPI, " ", List.of("http://localhost:4567/")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new PasSubscriptionProperties.Registration(
                    null, "1987654328", List.of("http://localhost:4567/")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aRegistrationNeedsAtLeastOneEndpointPrefix() {
    assertThatThrownBy(() -> new PasSubscriptionProperties.Registration(NPI, "1987654328", null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("endpoint prefix");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://localhost:4567",
        "ftp://localhost:4567/",
        "/relative/",
        "http://user@localhost:4567/",
        "http://localhost:4567/?q=1",
        "http://localhost:4567/#top",
      })
  void aPrefixMustBeAWebUrlEndingWithASlash(String prefix) {
    assertThatThrownBy(() -> registration(prefix))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("end with a slash");
  }
}
