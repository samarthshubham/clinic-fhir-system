package io.github.samarthshubham.payer.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import io.github.samarthshubham.payer.security.SmartScope;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ProviderExportRequestTest {
  @Test
  void forwardsOnlyParsedScopeAndTypeConstraints() {
    var request =
        new ProviderExportRequest(
            Map.of(
                "exportType", List.of("hl7.fhir.us.davinci-pdex#provider-delta"),
                "_since", List.of("2026-06-01T00:00:00Z"),
                "_until", List.of("2026-06-30T00:00:00Z"),
                "_type", List.of("Patient,Observation,Patient"),
                "_outputFormat", List.of("application/ndjson"),
                "_typeFilter", List.of("Observation?code=weight"),
                "patient", List.of("Patient/member-a", "Patient/member-b")));
    var scopes = SmartScope.parseAll("system/Patient.rs system/Observation.r");
    var types = request.types(scopes);
    assertThat(types).containsExactly("Patient", "Observation");
    var parameters = request.upstream(request.cohort(Set.of("Patient/member-a")), types);
    assertThat(parameters.getParameter())
        .anySatisfy(
            parameter -> {
              assertThat(parameter.getName()).isEqualTo("patient");
              assertThat(((Reference) parameter.getValue()).getReference())
                  .isEqualTo("Patient/member-a");
            });
    assertThatThrownBy(
            () -> request.types(SmartScope.parseAll("patient/Patient.rs system/Observation.r")))
        .isInstanceOf(ForbiddenOperationException.class);
  }

  @Test
  void payerToPayerExportsAcceptOnlyThePayerToPayerType() {
    var types = ProviderExportRequest.PAYER_TO_PAYER_EXPORTS;
    assertThat(new ProviderExportRequest(Map.of(), types).exportTypes()).isEqualTo(types);
    assertThat(
            new ProviderExportRequest(
                Map.of("exportType", List.of("hl7.fhir.us.davinci-pdex#payertopayer")), types))
        .isNotNull();
    assertThatThrownBy(
            () ->
                new ProviderExportRequest(
                    Map.of("exportType", List.of("hl7.fhir.us.davinci-pdex#provider-download")),
                    types))
        .isInstanceOf(InvalidRequestException.class);
  }

  @ParameterizedTest
  @CsvSource({
    "_type, Binary",
    "_since, yesterday",
    "_until, 2026-01-04",
    "_outputFormat, application/json",
    "exportType, hl7.fhir.us.davinci-pdex#provider-delta",
    "exportType, hl7.fhir.us.davinci-pdex#payertopayer",
    "_mdm, true",
    "_typeFilter, Invalid?foo=bar"
  })
  void rejectsUnsupportedParameters(String key, String value) {
    var scopes = SmartScope.parseAll("system/Patient.r");
    assertThatThrownBy(
            () -> {
              var request = new ProviderExportRequest(Map.of(key, List.of(value)));
              request.upstream(Set.of(), request.types(scopes));
            })
        .isInstanceOf(InvalidRequestException.class);
  }
}
