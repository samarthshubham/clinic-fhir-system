package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.context.FhirContext;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import io.github.samarthshubham.payer.exception.CdexDeliveryException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.hl7.fhir.r4.model.Task;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class CdexTaskDelivery {

  static final MediaType FHIR_JSON = MediaType.parseMediaType("application/fhir+json");

  private final FhirContext fhir;
  private final RestClient client;
  private final String baseUrl;
  private final byte[] key;
  private final Clock clock;

  public CdexTaskDelivery(
      FhirContext fhir,
      Clock clock,
      @Value("${payer.cdex.clinic-url}") String baseUrl,
      @Value("${payer.cdex.system-secret}") String secret) {
    this.fhir = fhir;
    this.clock = clock;
    this.baseUrl = baseUrl.replaceAll("/+$", "");
    this.key = secret.getBytes(StandardCharsets.UTF_8);
    var requests =
        new JdkClientHttpRequestFactory(
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    requests.setReadTimeout(Duration.ofSeconds(30));
    this.client = RestClient.builder().requestFactory(requests).build();
  }

  boolean enabled() {
    return key.length >= 32 && !baseUrl.isBlank();
  }

  void send(Task task) {
    if (!enabled()) {
      throw new CdexDeliveryException();
    }
    try {
      var result =
          client
              .post()
              .uri(baseUrl + "/fhir/Task")
              .contentType(FHIR_JSON)
              .accept(FHIR_JSON)
              .headers(headers -> headers.setBearerAuth(systemToken()))
              .body(fhir.newJsonParser().encodeResourceToString(task))
              .retrieve()
              .toBodilessEntity();
      if (!result.getStatusCode().is2xxSuccessful()) {
        throw new CdexDeliveryException();
      }
    } catch (RestClientException e) {
      throw new CdexDeliveryException();
    }
  }

  private String systemToken() {
    Instant now = clock.instant();
    JwtClaimsSet claims =
        JwtClaimsSet.builder()
            .issuer("payer-api")
            .subject("payer-api")
            .audience(List.of("clinic-api"))
            .id(UUID.randomUUID().toString())
            .issuedAt(now)
            .expiresAt(now.plusSeconds(120))
            .claim("token_type", "access")
            .claim("client_id", "payer-api")
            .claim("scope", "system/Task.c")
            .build();
    return new NimbusJwtEncoder(new ImmutableSecret<>(key))
        .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
        .getTokenValue();
  }
}
