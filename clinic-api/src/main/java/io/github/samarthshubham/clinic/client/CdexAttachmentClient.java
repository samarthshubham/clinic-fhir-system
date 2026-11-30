package io.github.samarthshubham.clinic.client;

import ca.uhn.fhir.context.FhirContext;
import io.github.samarthshubham.clinic.config.PayerApiConfig;
import io.github.samarthshubham.clinic.config.PayerApiProperties;
import java.time.Duration;
import org.hl7.fhir.r4.model.Parameters;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
public class CdexAttachmentClient {
  private static final MediaType FHIR_JSON = MediaType.parseMediaType("application/fhir+json");

  private final RestClient client;
  private final PayerTokenClient token;
  private final FhirContext fhir;
  private final String endpoint;

  @Autowired
  public CdexAttachmentClient(
      RestClient.Builder builder,
      PayerApiProperties payer,
      PayerTokenClient token,
      FhirContext fhir,
      @Value("${clinic.cdex.submission-url}") String endpoint) {
    this(
        PayerApiConfig.payerApiRestClient(builder, payer.baseUrl(), Duration.ofSeconds(30)),
        token,
        fhir,
        endpoint);
  }

  CdexAttachmentClient(
      RestClient client, PayerTokenClient token, FhirContext fhir, String endpoint) {
    this.client = client;
    this.token = token;
    this.fhir = fhir;
    this.endpoint = endpoint;
  }

  public void submit(Parameters documents) {
    try {
      client
          .post()
          .uri(java.net.URI.create(endpoint))
          .headers(headers -> headers.setBearerAuth(token.accessToken()))
          .contentType(FHIR_JSON)
          .accept(FHIR_JSON)
          .body(fhir.newJsonParser().encodeResourceToString(documents))
          .retrieve()
          .toBodilessEntity();
    } catch (RestClientResponseException e) {
      if (e.getStatusCode().value() == 401) {
        token.evict();
      }
      throw new PayerApiException(
          "Document submission failed with HTTP " + e.getStatusCode().value());
    } catch (RestClientException e) {
      throw new PayerApiException("Document submission could not be confirmed");
    }
  }
}
