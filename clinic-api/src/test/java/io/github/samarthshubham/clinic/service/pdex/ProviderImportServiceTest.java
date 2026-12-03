package io.github.samarthshubham.clinic.service.pdex;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.ICriterion;
import ca.uhn.fhir.rest.gclient.ITransactionTyped;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import io.github.samarthshubham.clinic.client.ProviderExportClient;
import io.github.samarthshubham.clinic.client.ProviderExportClient.ExportFile;
import io.github.samarthshubham.clinic.config.PayerApiProperties;
import io.github.samarthshubham.clinic.dto.ProviderImportResult;
import io.github.samarthshubham.clinic.exception.ProviderImportUnavailableException;
import io.github.samarthshubham.clinic.mapper.CoverageMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.ExplanationOfBenefit;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ProviderImportServiceTest {
  private final ProviderExportClient export = mock(ProviderExportClient.class);
  private final IGenericClient fhir = mock(IGenericClient.class, RETURNS_DEEP_STUBS);
  private final FhirContext context = FhirContext.forR4Cached();
  private final ProviderImportService service =
      new ProviderImportService(
          export,
          fhir,
          context,
          new PayerApiProperties(
              "https://payer.example", "clinic", "test-only", "", Duration.ofSeconds(2), "payer"));
  private final HashMap<String, Resource> stored = new HashMap<>();

  @BeforeEach
  void wireFhir() {
    var local = new Patient().setBirthDateElement(new DateType("1963-09-03"));
    local.setId("clinic-patient");
    stored.put("Patient/clinic-patient", local);
    when(fhir.getServerBase()).thenReturn("https://clinic.example/fhir");
    var coverage =
        new Coverage()
            .setStatus(Coverage.CoverageStatus.ACTIVE)
            .setBeneficiary(new Reference("Patient/clinic-patient"))
            .addPayor(
                new Reference("Organization/payer")
                    .setIdentifier(
                        new Identifier().setSystem(CoverageMapper.PAYER_SYSTEM).setValue("payer")));
    coverage.setId("clinic-coverage");
    coverage.addIdentifier().setSystem(CoverageMapper.MEMBER_ID_SYSTEM).setValue("PHP-10003");
    var matches = new Bundle();
    matches.addEntry().setResource(coverage);
    when(fhir.search()
            .forResource(Coverage.class)
            .where(any(ICriterion.class))
            .count(100)
            .returnBundle(Bundle.class)
            .execute())
        .thenReturn(matches);
    var read = fhir.read();
    for (String type : List.of("Patient", "ExplanationOfBenefit", "Provenance")) {
      var typedRead = read.resource(type);
      when(typedRead.withId(any(String.class)))
          .thenAnswer(
              call -> {
                String key = type + "/" + call.getArgument(0, String.class);
                var executable = mock(ca.uhn.fhir.rest.gclient.IReadExecutable.class);
                when(executable.execute())
                    .thenAnswer(
                        unused -> {
                          if (!stored.containsKey(key)) {
                            throw new ResourceNotFoundException("missing");
                          }
                          return stored.get(key);
                        });
                return executable;
              });
    }
    when(fhir.transaction().withBundle(any(Bundle.class)))
        .thenAnswer(
            call -> {
              Bundle request = call.getArgument(0);
              @SuppressWarnings("unchecked")
              ITransactionTyped<Bundle> execution = mock(ITransactionTyped.class);
              when(execution.execute())
                  .thenAnswer(
                      unused -> {
                        var result = new Bundle().setType(Bundle.BundleType.TRANSACTIONRESPONSE);
                        request
                            .getEntry()
                            .forEach(
                                entry -> {
                                  stored.put(entry.getRequest().getUrl(), entry.getResource());
                                  result.addEntry().getResponse().setStatus("200 OK");
                                });
                        return result;
                      });
              return execution;
            });
    org.mockito.Mockito.clearInvocations(fhir);
  }

  @Test
  void importsThePublishedPriorAuthShapeAndDeduplicatesAnExportRerun() throws IOException {
    var files = files();
    assertThat(service.importFiles(files, "admin"))
        .isEqualTo(new ProviderImportResult(null, 1, 0, 0));
    var claim =
        stored.values().stream()
            .filter(ExplanationOfBenefit.class::isInstance)
            .map(ExplanationOfBenefit.class::cast)
            .findFirst()
            .orElseThrow();
    var provenance =
        stored.values().stream()
            .filter(Provenance.class::isInstance)
            .map(Provenance.class::cast)
            .findFirst()
            .orElseThrow();
    assertThat(claim.getPatient().getReference()).isEqualTo("Patient/clinic-patient");
    assertThat(claim.getInsuranceFirstRep().getCoverage().getReference())
        .isEqualTo("Coverage/clinic-coverage");
    assertThat(provenance.getTargetFirstRep().getReference()).isEqualTo(claim.getId());
    assertThat(provenance.getEntityFirstRep().getWhat().getReference())
        .isEqualTo(
            "https://payer.example/fhir/ExplanationOfBenefit/prior-auth-polysomnography-gerald-horton/_history/7");
    assertThat(provenance.getAgentFirstRep().getWho().getIdentifier().getValue())
        .isEqualTo("admin");

    assertThat(service.importFiles(files, "second-admin"))
        .isEqualTo(new ProviderImportResult(null, 0, 1, 0));
    assertThat(stored).hasSize(3);
  }

  @Test
  void deduplicatesUnversionedImportsWithAHapiSourceFragment() throws IOException {
    var unversioned = new ArrayList<>(files());
    ExportFile claimFile = unversioned.removeLast();
    unversioned.add(
        new ExportFile(claimFile.type(), claimFile.ndjson().replace(",\"versionId\":\"7\"", "")));
    assertThat(service.importFiles(unversioned, "admin").imported()).isEqualTo(1);
    var claim =
        stored.values().stream()
            .filter(ExplanationOfBenefit.class::isInstance)
            .findFirst()
            .orElseThrow();
    assertThat(claim.getMeta().getSource()).doesNotContain("/_history/");
    claim.getMeta().setSource(claim.getMeta().getSource() + "#hapi-request-id");
    assertThat(service.importFiles(unversioned, "admin").unchanged()).isEqualTo(1);
    assertThat(stored).hasSize(3);
  }

  @Test
  void skipsRecordsWhenTheMemberCannotBeSafelyMatched() throws IOException {
    stored.clear();
    assertThat(service.importFiles(files(), "admin"))
        .isEqualTo(new ProviderImportResult(null, 0, 0, 1));
    verify(fhir, never()).transaction();
  }

  @Test
  void rejectsMalformedRowsBeforeAnyWrite() {
    assertThatThrownBy(
            () -> service.importFiles(List.of(new ExportFile("Patient", "not json")), "admin"))
        .isInstanceOf(ProviderImportUnavailableException.class);
    verify(fhir, never()).transaction();
  }

  @Test
  void pendingStatusDoesNotDownloadOrStore() {
    when(export.poll("job")).thenReturn(new ProviderExportClient.Poll(10, List.of()));
    assertThat(service.poll("job", "admin")).isEqualTo(new ProviderImportResult(10, 0, 0, 0));
    verify(export, never()).download(any());
    verify(fhir, never()).transaction();
  }

  private List<ExportFile> files() throws IOException {
    return List.of(
        fixture("Patient", "patients"),
        fixture("Coverage", "coverages"),
        fixture("ExplanationOfBenefit", "prior-auths"));
  }

  private ExportFile fixture(String type, String name) throws IOException {
    try (var stream =
        getClass().getResourceAsStream("/fixtures/davinci/pdex/export-" + name + ".ndjson")) {
      return new ExportFile(type, new String(stream.readAllBytes(), StandardCharsets.UTF_8));
    }
  }
}
