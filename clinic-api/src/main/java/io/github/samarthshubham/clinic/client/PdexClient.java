package io.github.samarthshubham.clinic.client;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.DataFormatException;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.samarthshubham.clinic.config.PayerApiProperties;
import io.github.samarthshubham.clinic.exception.InsuranceUnavailableException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.ExplanationOfBenefit;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
public class PdexClient {
  private static final MediaType FHIR_JSON = MediaType.valueOf("application/fhir+json");
  private static final String MEMBER_ACCESS_GRANT = "urn:praxis:oauth:grant-type:member-access";
  private static final String MEMBER_SCOPE = "patient/*.rs";

  private final RestClient payerApiRestClient;
  private final PayerApiProperties properties;
  private final FhirContext context;

  public PdexClient(
      RestClient payerApiRestClient, PayerApiProperties properties, FhirContext context) {
    this.payerApiRestClient = payerApiRestClient;
    this.properties = properties;
    this.context = context;
  }

  public Optional<MemberAccess> exchange(String memberId, LocalDate birthDate) {
    var form = new LinkedMultiValueMap<String, String>();
    form.add("grant_type", MEMBER_ACCESS_GRANT);
    form.add("member_id", memberId);
    form.add("birth_date", birthDate.toString());
    try {
      var token =
          payerApiRestClient
              .post()
              .uri("/oauth/token")
              .headers(
                  h ->
                      h.setBasicAuth(
                          URLEncoder.encode(properties.clientId(), StandardCharsets.UTF_8),
                          URLEncoder.encode(properties.clientSecret(), StandardCharsets.UTF_8)))
              .contentType(MediaType.APPLICATION_FORM_URLENCODED)
              .body(form)
              .retrieve()
              .body(MemberAccess.class);
      if (token == null
          || token.accessToken() == null
          || token.accessToken().isBlank()
          || token.patient() == null
          || !token.patient().matches("[A-Za-z0-9.-]{1,64}")
          || !MEMBER_SCOPE.equals(token.scope())) {
        throw new InsuranceUnavailableException();
      }
      return Optional.of(token);
    } catch (RestClientResponseException e) {
      if (e.getStatusCode().value() == 400 && isMemberMismatch(e)) {
        return Optional.empty();
      }
      throw new InsuranceUnavailableException();
    } catch (RestClientException e) {
      throw new InsuranceUnavailableException();
    }
  }

  public List<Coverage> coverages(MemberAccess token) {
    return search(Coverage.class, token);
  }

  public List<ExplanationOfBenefit> benefits(MemberAccess token) {
    return search(ExplanationOfBenefit.class, token);
  }

  private <T extends Resource> List<T> search(Class<T> type, MemberAccess token) {
    var matches = new ArrayList<T>();
    try {
      Bundle page;
      do {
        String body =
            payerApiRestClient
                .get()
                .uri(
                    "/fhir/{type}?patient=Patient/{member}&_count=50&_offset={offset}",
                    type.getSimpleName(),
                    token.patient(),
                    matches.size())
                .headers(h -> h.setBearerAuth(token.accessToken()))
                .accept(FHIR_JSON)
                .retrieve()
                .body(String.class);
        if (body == null || body.isBlank()) {
          throw new InsuranceUnavailableException();
        }
        page = context.newJsonParser().parseResource(Bundle.class, body);
        if (page.getType() != Bundle.BundleType.SEARCHSET
            || (!page.hasEntry() && page.getLink(Bundle.LINK_NEXT) != null)) {
          throw new InsuranceUnavailableException();
        }
        for (var entry : page.getEntry()) {
          var resource = entry.getResource();
          if (!type.isInstance(resource) || !belongsToMember(resource, token.patient())) {
            throw new InsuranceUnavailableException();
          }
          matches.add(type.cast(resource));
        }
      } while (page.getLink(Bundle.LINK_NEXT) != null);
      return List.copyOf(matches);
    } catch (RestClientException | DataFormatException e) {
      throw new InsuranceUnavailableException();
    }
  }

  private static boolean belongsToMember(Resource resource, String member) {
    var reference =
        switch (resource) {
          case Coverage coverage -> coverage.getBeneficiary();
          case ExplanationOfBenefit benefit -> benefit.getPatient();
          default -> throw new InsuranceUnavailableException();
        };
    var id = reference.getReferenceElement();
    return "Patient".equals(id.getResourceType()) && member.equals(id.getIdPart());
  }

  private static boolean isMemberMismatch(RestClientResponseException response) {
    try {
      var error = response.getResponseBodyAs(OAuthError.class);
      return error != null && "invalid_grant".equals(error.error());
    } catch (RestClientException e) {
      return false;
    }
  }

  public record MemberAccess(
      @JsonProperty("access_token") String accessToken, String patient, String scope) {
    @Override
    public String toString() {
      return "MemberAccess";
    }
  }

  private record OAuthError(String error) {}
}
