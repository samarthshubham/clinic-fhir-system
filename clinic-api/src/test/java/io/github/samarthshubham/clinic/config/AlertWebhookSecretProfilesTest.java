package io.github.samarthshubham.clinic.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

class AlertWebhookSecretProfilesTest {

  private static final String PROPERTY = "clinic.alerts.webhook-secret";

  @Test
  void baseConfigurationHasNoDefaultSecret() throws IOException {
    assertThat(secretIn("application.yaml")).isEqualTo("${CLINIC_ALERTS_WEBHOOK_SECRET:}");
  }

  @Test
  void devProfileKeepsItsDevOnlyDefault() throws IOException {
    assertThat(secretIn("application-dev.yaml"))
        .isEqualTo("${CLINIC_ALERTS_WEBHOOK_SECRET:dev-only-alert-secret}");
  }

  private static Object secretIn(String resource) throws IOException {
    PropertySource<?> source =
        new YamlPropertySourceLoader().load(resource, new ClassPathResource(resource)).get(0);
    return source.getProperty(PROPERTY);
  }
}
