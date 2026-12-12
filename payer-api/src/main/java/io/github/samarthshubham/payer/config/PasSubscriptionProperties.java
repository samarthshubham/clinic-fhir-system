package io.github.samarthshubham.payer.config;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("payer.pas-subscriptions")
public record PasSubscriptionProperties(
    Map<String, Registration> clients, List<Duration> deliveryDelays) {

  private static final List<Duration> DEFAULT_DELAYS =
      List.of(
          Duration.ofSeconds(1),
          Duration.ofSeconds(2),
          Duration.ofSeconds(4),
          Duration.ofSeconds(8),
          Duration.ofSeconds(16));

  public PasSubscriptionProperties {
    clients = clients == null ? Map.of() : Map.copyOf(clients);
    deliveryDelays =
        deliveryDelays == null || deliveryDelays.isEmpty()
            ? DEFAULT_DELAYS
            : List.copyOf(deliveryDelays);
  }

  public Optional<Registration> registration(String clientId) {
    return Optional.ofNullable(clientId).map(clients::get);
  }

  public record Registration(
      String organizationIdentifierSystem,
      String organizationIdentifier,
      List<String> endpointPrefixes) {

    public Registration {
      if (isBlank(organizationIdentifierSystem) || isBlank(organizationIdentifier)) {
        throw new IllegalArgumentException(
            "PAS subscriptions need the client's organization identifier system and value");
      }
      endpointPrefixes = endpointPrefixes == null ? List.of() : List.copyOf(endpointPrefixes);
      if (endpointPrefixes.isEmpty()) {
        throw new IllegalArgumentException(
            "PAS subscriptions need at least one allowed notification endpoint prefix");
      }
      endpointPrefixes.forEach(Registration::requireWebPrefix);
    }

    public String filterValue() {
      return organizationIdentifierSystem + "|" + organizationIdentifier;
    }

    public boolean allows(URI endpoint) {
      if (endpoint == null
          || !endpoint.isAbsolute()
          || endpoint.getRawUserInfo() != null
          || endpoint.getRawFragment() != null
          || endpoint.getHost() == null
          || !isWeb(endpoint)) {
        return false;
      }
      String path = endpoint.getPath();
      if (path == null || List.of(path.split("/")).contains("..")) {
        return false;
      }
      String normalized = endpoint.normalize().toString();
      return endpointPrefixes.stream().anyMatch(normalized::startsWith);
    }

    private static void requireWebPrefix(String prefix) {
      URI uri = URI.create(prefix);
      if (!uri.isAbsolute()
          || !isWeb(uri)
          || uri.getHost() == null
          || uri.getRawUserInfo() != null
          || uri.getRawQuery() != null
          || uri.getRawFragment() != null
          || !prefix.endsWith("/")) {
        throw new IllegalArgumentException(
            "PAS subscription endpoint prefixes must be http(s) URLs that end with a slash");
      }
    }

    private static boolean isWeb(URI uri) {
      return "http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme());
    }

    private static boolean isBlank(String value) {
      return value == null || value.isBlank();
    }
  }
}
