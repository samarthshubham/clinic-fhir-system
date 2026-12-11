package io.github.samarthshubham.payer.config;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "payer.crd")
public record CrdProperties(
    String payerName,
    List<PayerIdentifier> payerIdentifiers,
    List<String> prefetchFhirServers,
    URI serviceBaseUrl,
    List<TrustedClient> trustedClients) {

  public CrdProperties {
    payerIdentifiers = payerIdentifiers == null ? List.of() : List.copyOf(payerIdentifiers);
    prefetchFhirServers =
        prefetchFhirServers == null
            ? List.of()
            : prefetchFhirServers.stream().map(CrdProperties::withoutTrailingSlash).toList();
    trustedClients = trustedClients == null ? List.of() : List.copyOf(trustedClients);
    if (!trustedClients.isEmpty() && !isHttpUrl(serviceBaseUrl)) {
      throw new IllegalArgumentException(
          "payer.crd.service-base-url (env CRD_SERVICE_BASE_URL) must be the absolute base URL"
              + " that trusted CDS clients call, without /cds-services");
    }
    if (trustedClients.stream().map(TrustedClient::issuer).distinct().count()
        != trustedClients.size()) {
      throw new IllegalArgumentException("payer.crd.trusted-clients: an issuer is listed twice");
    }
  }

  public boolean isOurPayer(String system, String value) {
    return payerIdentifiers.stream()
        .anyMatch(
            identifier -> identifier.system().equals(system) && identifier.value().equals(value));
  }

  public boolean mayFetchPrefetchFrom(String fhirServer) {
    return fhirServer != null && prefetchFhirServers.contains(withoutTrailingSlash(fhirServer));
  }

  public Optional<TrustedClient> findTrustedClient(String issuer) {
    return trustedClients.stream().filter(client -> client.issuer().equals(issuer)).findFirst();
  }

  public String serviceAudience(String requestPath) {
    return withoutTrailingSlash(serviceBaseUrl.toString()) + requestPath;
  }

  private static String withoutTrailingSlash(String url) {
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }

  private static boolean isHttpUrl(URI url) {
    return url != null
        && url.isAbsolute()
        && url.getHost() != null
        && ("https".equals(url.getScheme()) || "http".equals(url.getScheme()));
  }

  public record PayerIdentifier(String system, String value) {}

  public record TrustedClient(String issuer, URI jwksUri) {

    public TrustedClient {
      if (issuer == null || !URI.create(issuer).isAbsolute()) {
        throw new IllegalArgumentException(
            "payer.crd.trusted-clients: issuer '" + issuer + "' must be an absolute URI");
      }
      if (!isHttpUrl(jwksUri)) {
        throw new IllegalArgumentException(
            "payer.crd.trusted-clients: client '" + issuer + "' needs an http(s) jwks-uri");
      }
    }
  }
}
