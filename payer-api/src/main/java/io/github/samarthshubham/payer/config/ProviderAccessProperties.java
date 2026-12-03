package io.github.samarthshubham.payer.config;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("payer.provider-access")
public record ProviderAccessProperties(Map<String, Registration> clients) {

  public ProviderAccessProperties {
    clients = clients == null ? Map.of() : Map.copyOf(clients);
  }

  public record Registration(String organizationId, String groupId) {
    public Registration {
      if (!logicalId(organizationId) || !logicalId(groupId)) {
        throw new IllegalArgumentException(
            "Provider Access requires valid Organization and Group ids");
      }
    }

    private static boolean logicalId(String value) {
      return value != null && value.matches("[A-Za-z0-9.-]{1,64}");
    }
  }
}
