package io.github.samarthshubham.payer.config;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import io.github.samarthshubham.payer.security.Role;
import io.github.samarthshubham.payer.security.SmartScope;
import java.net.URI;
import java.text.ParseException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

@ConfigurationProperties(prefix = "payer.auth")
public record AuthProperties(
    String jwtSecret,
    String issuer,
    Duration accessTokenTtl,
    Duration refreshTokenTtl,
    Duration clientTokenTtl,
    List<User> users,
    List<Client> clients,
    URI tokenUrl) {

  public AuthProperties {
    if (tokenUrl == null || !tokenUrl.isAbsolute()) {
      throw new IllegalArgumentException(
          "payer.auth.token-url (env PAYER_TOKEN_URL) must be the absolute URL of /oauth/token");
    }
    users = users == null ? List.of() : List.copyOf(users);
    clients = clients == null ? List.of() : List.copyOf(clients);
    for (Client client : clients) {
      for (String scope : client.scopes()) {
        boolean systemScope =
            SmartScope.parse(scope)
                .filter(parsed -> parsed.context() == SmartScope.Context.SYSTEM)
                .isPresent();
        if (!systemScope) {
          throw new IllegalArgumentException(
              "payer.auth.clients: client '"
                  + client.clientId()
                  + "' has '"
                  + scope
                  + "', which is not a SMART v2 system scope");
        }
      }
    }
  }

  public Optional<User> findUser(String username) {
    return users.stream().filter(user -> user.username().equals(username)).findFirst();
  }

  public Optional<Client> findClient(String clientId) {
    return clients.stream().filter(client -> client.clientId().equals(clientId)).findFirst();
  }

  public record User(
      String username,
      String passwordHash,
      Role role,
      String firstName,
      String lastName,
      String title) {}

  public record Client(
      String clientId,
      String clientSecretHash,
      List<String> scopes,
      boolean memberAccess,
      String jwks,
      URI jwksUri) {

    @ConstructorBinding
    public Client {
      scopes = scopes == null ? List.of() : List.copyOf(scopes);
      long methods = Stream.of(clientSecretHash, jwks, jwksUri).filter(Objects::nonNull).count();
      if (methods != 1) {
        throw new IllegalArgumentException(
            "payer.auth.clients: client '"
                + clientId
                + "' needs exactly one of client-secret-hash, jwks or jwks-uri");
      }
      if (jwks != null) {
        parsePublicKeys(clientId, jwks);
      }
    }

    public Client(
        String clientId, String clientSecretHash, List<String> scopes, boolean memberAccess) {
      this(clientId, clientSecretHash, scopes, memberAccess, null, null);
    }

    public boolean asymmetric() {
      return clientSecretHash == null;
    }

    public JWKSet publicKeys() {
      return jwks == null ? null : parsePublicKeys(clientId, jwks);
    }

    private static JWKSet parsePublicKeys(String clientId, String jwks) {
      JWKSet keys;
      try {
        keys = JWKSet.parse(jwks);
      } catch (ParseException e) {
        throw new IllegalArgumentException(
            "payer.auth.clients: client '" + clientId + "' has an unreadable jwks", e);
      }
      if (keys.getKeys().isEmpty() || keys.getKeys().stream().anyMatch(JWK::isPrivate)) {
        throw new IllegalArgumentException(
            "payer.auth.clients: client '" + clientId + "' jwks must hold only public keys");
      }
      return keys;
    }
  }
}
