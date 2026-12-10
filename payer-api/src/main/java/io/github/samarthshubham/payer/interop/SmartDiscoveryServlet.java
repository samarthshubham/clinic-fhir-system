package io.github.samarthshubham.payer.interop;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.samarthshubham.payer.config.AuthProperties;
import io.github.samarthshubham.payer.security.SignedJwtVerifier;
import io.github.samarthshubham.payer.service.TokenService;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

public final class SmartDiscoveryServlet extends HttpServlet {
  private final ObjectMapper mapper;
  private final List<String> scopes;

  public SmartDiscoveryServlet(ObjectMapper mapper, AuthProperties auth) {
    this.mapper = mapper;
    scopes =
        Stream.concat(
                Stream.of(TokenService.MEMBER_SCOPE),
                auth.clients().stream().flatMap(client -> client.scopes().stream()))
            .distinct()
            .sorted()
            .toList();
  }

  @Override
  protected void doGet(HttpServletRequest request, HttpServletResponse response)
      throws IOException {
    String tokenUrl =
        ServletUriComponentsBuilder.fromContextPath(request)
            .path("/oauth/token")
            .build()
            .toUriString();
    response.setContentType("application/json");
    Map<String, Object> configuration = new LinkedHashMap<>();
    configuration.put("token_endpoint", tokenUrl);
    configuration.put(
        "capabilities",
        List.of(
            "client-confidential-symmetric",
            "client-confidential-asymmetric",
            "permission-patient",
            "permission-v2"));
    configuration.put("grant_types_supported", List.of("client_credentials"));
    configuration.put("scopes_supported", scopes);
    configuration.put(
        "token_endpoint_auth_methods_supported",
        List.of("client_secret_basic", "client_secret_post", "private_key_jwt"));
    configuration.put(
        "token_endpoint_auth_signing_alg_values_supported", SignedJwtVerifier.ALGORITHMS);
    configuration.put("code_challenge_methods_supported", List.of());
    response.setContentType("application/json");
    mapper.writeValue(response.getOutputStream(), configuration);
  }
}
