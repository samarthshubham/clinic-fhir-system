package io.github.samarthshubham.clinic.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import io.github.samarthshubham.clinic.config.PayerApiProperties;
import io.github.samarthshubham.clinic.exception.ProviderImportUnavailableException;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class ProviderExportClientTest {
  private static final String BASE = "https://payer.example";
  private static final String GROUP = BASE + "/fhir/Group/clinic-attribution";
  private static final String JOB = "5c166b90-0f41-48d7-a2a4-e31063eb38dd";
  private static final String KICKOFF =
      GROUP
          + "/$export?_type=Condition,Coverage,Encounter,ExplanationOfBenefit,MedicationDispense,Observation,Patient";
  private static final String STATUS = GROUP + "/$export-status?job=" + JOB;
  private static final String FILE = GROUP + "/$export-file?job=" + JOB + "&file=0";
  private final RestClient.Builder builder = RestClient.builder();
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final PayerTokenClient tokens = mock(PayerTokenClient.class);
  private final PayerApiProperties properties =
      new PayerApiProperties(BASE, "clinic-api", "test-only", "", Duration.ofSeconds(2), "payer");
  private final ProviderExportClient client =
      new ProviderExportClient(builder.build(), tokens, properties, "clinic-attribution");

  @BeforeEach
  void token() {
    when(tokens.accessToken()).thenReturn("export-token");
  }

  @Test
  void completesTheBulkExchangeWithAnAuthenticatedDownload() {
    server
        .expect(requestTo(KICKOFF))
        .andExpect(method(HttpMethod.GET))
        .andExpect(header("Prefer", "respond-async"))
        .andExpect(header("Authorization", "Bearer export-token"))
        .andRespond(withStatus(HttpStatus.ACCEPTED).header("Content-Location", STATUS));
    server
        .expect(requestTo(STATUS))
        .andExpect(header("Authorization", "Bearer export-token"))
        .andRespond(withStatus(HttpStatus.ACCEPTED).header("Retry-After", "12"));
    server
        .expect(requestTo(STATUS))
        .andRespond(withSuccess(manifest(FILE), MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(FILE))
        .andExpect(header("Authorization", "Bearer export-token"))
        .andRespond(
            withSuccess(
                "{\"resourceType\":\"Observation\"}\n",
                MediaType.parseMediaType("application/fhir+ndjson")));

    assertThat(client.start()).isEqualTo(JOB);
    assertThat(client.poll(JOB).retryAfterSeconds()).isEqualTo(12);
    var done = client.poll(JOB);
    assertThat(done.retryAfterSeconds()).isNull();
    assertThat(client.download(done.files()))
        .containsExactly(
            new ProviderExportClient.ExportFile(
                "Observation", "{\"resourceType\":\"Observation\"}\n"));
    server.verify();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://untrusted.example/fhir/Group/clinic-attribution/$export-status",
        "/fhir/Group/other/$export-status",
        "/fhir/Group/clinic-attribution/$export-status?job=other"
      })
  void refusesUntrustedStatusLocation(String location) {
    server
        .expect(requestTo(KICKOFF))
        .andRespond(withStatus(HttpStatus.ACCEPTED).header("Content-Location", location));
    assertThatThrownBy(client::start).isInstanceOf(ProviderImportUnavailableException.class);
    server.verify();
  }

  @Test
  void refusesManifestFileThatBelongsToAnotherJob() {
    server
        .expect(requestTo(STATUS))
        .andRespond(withSuccess(manifest(FILE.replace(JOB, "other")), MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> client.poll(JOB))
        .isInstanceOf(ProviderImportUnavailableException.class);
    server.verify();
  }

  @Test
  void refusesManifestWithAnErrorFile() {
    server
        .expect(requestTo(STATUS))
        .andRespond(
            withSuccess(
                """
        {"requiresAccessToken":true, "output":[], "error":[{"type":"OperationOutcome","url":"/errors"}]}
        """,
                MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> client.poll(JOB))
        .isInstanceOf(ProviderImportUnavailableException.class);
    server.verify();
  }

  @Test
  void refusesUnconfiguredExport() {
    var disabled = new ProviderExportClient(builder.build(), tokens, properties, "");
    assertThatThrownBy(disabled::start)
        .isInstanceOf(ProviderImportUnavailableException.class)
        .hasMessageContaining("not configured");
  }

  private static String manifest(String file) {
    return """
        {"requiresAccessToken":true,"output":[{"type":"Observation","url":"%s"}],"error":[]}
        """
        .formatted(file);
  }
}
