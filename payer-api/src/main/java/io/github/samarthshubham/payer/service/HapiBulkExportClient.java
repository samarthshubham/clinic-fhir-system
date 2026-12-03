package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.UnclassifiedServerFailureException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.hl7.fhir.r4.model.Parameters;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class HapiBulkExportClient {

  private static final Pattern JOB_QUERY = Pattern.compile("_jobId=([A-Za-z0-9.-]{1,64})");
  private static final Pattern BINARY = Pattern.compile("Binary/([A-Za-z0-9.-]{1,64})");
  private static final String STATUS = "/$export-poll-status";
  static final String NDJSON = "application/fhir+ndjson";
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private final FhirContext fhir;
  private final ObjectMapper mapper;
  private final URI base;

  public HapiBulkExportClient(
      FhirContext fhir, ObjectMapper mapper, @Value("${fhir.server.url}") String base) {
    this.fhir = fhir;
    this.mapper = mapper;
    this.base = URI.create(base.replaceAll("/+$", ""));
  }

  String launch(Parameters parameters) {
    var response =
        send(
            request("/Patient/$export")
                .header("Prefer", "respond-async")
                .header("Content-Type", "application/fhir+json")
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        fhir.newJsonParser().encodeResourceToString(parameters)))
                .build(),
            HttpResponse.BodyHandlers.discarding());
    if (response.statusCode() == 400 || response.statusCode() == 422) {
      throw new InvalidRequestException("Payer FHIR store rejected the export parameters");
    }
    if (response.statusCode() != 202) {
      throw unavailable();
    }
    URI location = upstreamUri(response.headers().firstValue("Content-Location").orElse(""));
    var job = JOB_QUERY.matcher(location.getRawQuery() == null ? "" : location.getRawQuery());
    if (!location.getRawPath().equals(base.getRawPath() + STATUS) || !job.matches()) {
      throw unavailable();
    }
    return job.group(1);
  }

  Progress poll(String jobId) {
    var response =
        send(
            request(STATUS + "?_jobId=" + jobId).GET().build(),
            HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() == 202) {
      return new Progress(
          null, List.of(), response.headers().firstValue("Retry-After").orElse("120"));
    }
    if (response.statusCode() == 404 || response.statusCode() == 410) {
      throw new ResourceNotFoundException("Export job is unavailable");
    }
    if (response.statusCode() != 200) {
      throw unavailable();
    }
    try {
      JsonNode manifest = mapper.readTree(response.body());
      if (manifest == null) {
        throw unavailable();
      }
      Instant time = Instant.parse(manifest.path("transactionTime").asText());
      JsonNode outputs = manifest.path("output");
      if (!outputs.isArray()) {
        throw unavailable();
      }
      List<File> files = new ArrayList<>();
      for (JsonNode output : outputs) {
        URI location = upstreamUri(output.path("url").asText());
        if (location.getRawQuery() != null
            || !location.getRawPath().startsWith(base.getRawPath() + "/")) {
          throw unavailable();
        }
        var file = BINARY.matcher(location.getRawPath().substring(base.getRawPath().length() + 1));
        if (!file.matches()) {
          throw unavailable();
        }
        files.add(new File(output.path("type").asText(), file.group(1)));
      }
      return new Progress(time, List.copyOf(files), null);
    } catch (IOException | java.time.format.DateTimeParseException e) {
      throw unavailable();
    }
  }

  void cancel(String jobId) {
    var response =
        send(
            request(STATUS + "?_jobId=" + jobId).DELETE().build(),
            HttpResponse.BodyHandlers.discarding());
    if (response.statusCode() != 202
        && response.statusCode() != 404
        && response.statusCode() != 410) {
      throw unavailable();
    }
  }

  InputStream file(String binaryId) throws IOException {
    var response =
        send(
            request("/Binary/" + binaryId).header("Accept", NDJSON).GET().build(),
            HttpResponse.BodyHandlers.ofInputStream());
    if (response.statusCode() != 200
        || response
            .headers()
            .firstValue("Content-Type")
            .map(type -> type.split(";", 2)[0].strip())
            .filter(
                type ->
                    NDJSON.equalsIgnoreCase(type) || "application/ndjson".equalsIgnoreCase(type))
            .isEmpty()) {
      response.body().close();
      throw unavailable();
    }
    return response.body();
  }

  private URI upstreamUri(String value) {
    try {
      URI resolved = URI.create(base.toString() + "/").resolve(value);
      if (!base.getScheme().equals(resolved.getScheme())
          || !base.getRawAuthority().equals(resolved.getRawAuthority())
          || resolved.getRawFragment() != null) {
        throw unavailable();
      }
      return resolved;
    } catch (IllegalArgumentException e) {
      throw unavailable();
    }
  }

  private HttpRequest.Builder request(String path) {
    return HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(30));
  }

  private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
    try {
      return http.send(request, handler);
    } catch (IOException e) {
      throw unavailable();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw unavailable();
    }
  }

  static UnclassifiedServerFailureException unavailable() {
    return new UnclassifiedServerFailureException(502, "Payer FHIR export is unavailable");
  }

  record File(String type, String binaryId) {}

  record Progress(Instant time, List<File> files, String retryAfter) {}
}
