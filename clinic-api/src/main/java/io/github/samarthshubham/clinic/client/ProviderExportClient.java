package io.github.samarthshubham.clinic.client;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.samarthshubham.clinic.config.PayerApiProperties;
import io.github.samarthshubham.clinic.exception.ProviderImportUnavailableException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class ProviderExportClient {
  public static final String JOB_PATTERN = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
  private static final MediaType NDJSON = MediaType.parseMediaType("application/fhir+ndjson");
  private static final Set<String> TYPES =
      Set.of(
          "Patient",
          "Coverage",
          "ExplanationOfBenefit",
          "Encounter",
          "Condition",
          "Observation",
          "MedicationDispense");
  private static final int MAX_FILES = 50;
  private static final int MAX_BYTES = 16 * 1024 * 1024;
  private final RestClient client;
  private final PayerTokenClient tokens;
  private final URI base;
  private final String groupPath;

  public ProviderExportClient(
      RestClient payerApiRestClient,
      PayerTokenClient tokens,
      PayerApiProperties properties,
      @Value("${clinic.payer.provider-access-group:}") String groupId) {
    this.client = payerApiRestClient;
    this.tokens = tokens;
    this.base = URI.create(properties.baseUrl());
    if (!groupId.isEmpty() && !groupId.matches("[A-Za-z0-9.-]{1,64}")) {
      throw new IllegalArgumentException("Invalid Provider Access group configuration");
    }
    this.groupPath =
        groupId.isEmpty()
            ? null
            : base.getRawPath().replaceFirst("/$", "") + "/fhir/Group/" + groupId;
  }

  public String start() {
    if (groupPath == null) {
      throw new ProviderImportUnavailableException(
          "Provider Access is not configured for this clinic.");
    }
    URI kickoff =
        base.resolve(
            groupPath + "/$export?_type=" + String.join(",", TYPES.stream().sorted().toList()));
    try {
      return get(kickoff)
          .accept(MediaType.APPLICATION_JSON)
          .header("Prefer", "respond-async")
          .exchange(
              (request, response) -> {
                if (response.getStatusCode().value() != 202) {
                  throw unavailable();
                }
                URI status =
                    link(response.getHeaders().getFirst("Content-Location"), "/$export-status");
                String query = status.getRawQuery();
                if (query == null || !query.matches("job=" + JOB_PATTERN)) {
                  throw unavailable();
                }
                return query.substring("job=".length());
              });
    } catch (RestClientException | PayerApiException e) {
      throw unavailable();
    }
  }

  public Poll poll(String job) {
    if (groupPath == null || !job.matches(JOB_PATTERN)) {
      throw unavailable();
    }
    URI status = base.resolve(groupPath + "/$export-status?job=" + job);
    try {
      return get(status)
          .accept(MediaType.APPLICATION_JSON)
          .exchange(
              (request, response) -> {
                int code = response.getStatusCode().value();
                if (code == 202 || code == 429) {
                  return new Poll(
                      retrySeconds(response.getHeaders().getFirst("Retry-After")), List.of());
                }
                if (code != 200) {
                  throw unavailable();
                }
                return new Poll(null, manifest(response.bodyTo(JsonNode.class), job));
              });
    } catch (RestClientException | PayerApiException e) {
      throw unavailable();
    }
  }

  public List<ExportFile> download(List<FileLink> files) {
    int remaining = MAX_BYTES;
    var payloads = new ArrayList<ExportFile>();
    try {
      for (FileLink file : files) {
        int limit = remaining;
        byte[] bytes =
            get(file.url())
                .accept(NDJSON)
                .exchange(
                    (request, response) -> {
                      if (response.getStatusCode().value() != 200
                          || !NDJSON.isCompatibleWith(response.getHeaders().getContentType())) {
                        throw unavailable();
                      }
                      byte[] body = response.getBody().readNBytes(limit + 1);
                      if (body.length > limit) {
                        throw unavailable();
                      }
                      return body;
                    });
        remaining -= bytes.length;
        payloads.add(new ExportFile(file.type(), new String(bytes, StandardCharsets.UTF_8)));
      }
      return payloads;
    } catch (RestClientException | PayerApiException e) {
      throw unavailable();
    }
  }

  private RestClient.RequestHeadersSpec<?> get(URI url) {
    return client.get().uri(url).headers(headers -> headers.setBearerAuth(tokens.accessToken()));
  }

  private List<FileLink> manifest(JsonNode manifest, String job) {
    if (manifest == null
        || !manifest.path("output").isArray()
        || manifest.path("output").size() > MAX_FILES
        || !manifest.path("error").isEmpty()
        || !manifest.path("requiresAccessToken").asBoolean()) {
      throw unavailable();
    }
    var files = new LinkedHashSet<FileLink>();
    for (JsonNode entry : manifest.path("output")) {
      String type = entry.path("type").asText();
      URI url = link(entry.path("url").asText(), "/$export-file");
      String query = url.getRawQuery();
      if (!TYPES.contains(type)
          || query == null
          || !query.matches("job=" + job + "&file=[0-9]{1,9}")) {
        throw unavailable();
      }
      files.add(new FileLink(type, url));
    }
    return List.copyOf(files);
  }

  private URI link(String raw, String operation) {
    if (raw == null) {
      throw unavailable();
    }
    try {
      URI link = base.resolve(raw);
      if (!base.getScheme().equalsIgnoreCase(link.getScheme())
          || !Objects.equals(base.getRawAuthority(), link.getRawAuthority())
          || link.getRawUserInfo() != null
          || link.getRawFragment() != null
          || !(groupPath + operation).equals(link.getRawPath())) {
        throw unavailable();
      }
      return link;
    } catch (IllegalArgumentException e) {
      throw unavailable();
    }
  }

  private static int retrySeconds(String value) {
    if (value != null && value.matches("[0-9]{1,3}")) {
      return Math.max(1, Integer.parseInt(value));
    }
    if (value != null) {
      try {
        Instant retry =
            ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        return (int)
            Math.clamp(
                Duration.between(Instant.now(), retry).toSeconds() + 1, 1, Integer.MAX_VALUE);
      } catch (DateTimeParseException e) {
        return 5;
      }
    }
    return 5;
  }

  private static ProviderImportUnavailableException unavailable() {
    return new ProviderImportUnavailableException(
        "The payer export could not be retrieved. Try again later.");
  }

  public record FileLink(String type, URI url) {}

  public record ExportFile(String type, String ndjson) {}

  public record Poll(Integer retryAfterSeconds, List<FileLink> files) {}
}
