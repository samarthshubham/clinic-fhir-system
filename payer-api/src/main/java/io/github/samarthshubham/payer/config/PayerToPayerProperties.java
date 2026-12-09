package io.github.samarthshubham.payer.config;

import java.util.Map;
import java.util.Optional;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("payer.payer-to-payer")
public record PayerToPayerProperties(Map<String, Partner> clients) {

  public PayerToPayerProperties {
    clients = clients == null ? Map.of() : Map.copyOf(clients);
  }

  public Optional<Partner> partner(String clientId) {
    return Optional.ofNullable(clientId).map(clients::get);
  }

  public record Partner(String payerIdentifierSystem, String payerIdentifier) {
    public Partner {
      if (payerIdentifierSystem == null
          || payerIdentifierSystem.isBlank()
          || payerIdentifier == null
          || payerIdentifier.isBlank()) {
        throw new IllegalArgumentException("Payer-to-Payer requires the partner payer identifier");
      }
    }

    public boolean is(String system, String value) {
      return payerIdentifierSystem.equals(system) && payerIdentifier.equals(value);
    }
  }
}
