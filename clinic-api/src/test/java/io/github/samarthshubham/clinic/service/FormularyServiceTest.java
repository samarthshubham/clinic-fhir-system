package io.github.samarthshubham.clinic.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServiceUnavailable;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ca.uhn.fhir.context.FhirContext;
import io.github.samarthshubham.clinic.config.PayerApiProperties;
import io.github.samarthshubham.clinic.dto.CoverageResponse;
import io.github.samarthshubham.clinic.dto.FormularyResponse.Drug;
import io.github.samarthshubham.clinic.exception.FormularyUnavailableException;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.TimeZone;
import org.hl7.fhir.r4.model.Basic;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.InsurancePlan;
import org.hl7.fhir.r4.model.MedicationKnowledge;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class FormularyServiceTest {

  private static final FhirContext FHIR = FhirContext.forR4Cached();
  private static final String PAYER = "http://payer.test";
  private static final String STRUCTURE =
      "http://hl7.org/fhir/us/davinci-drug-formulary/StructureDefinition/usdf-";
  private static final String PLAN = "Praxis Gold & Family";
  private static final String FORMULARY = "InsurancePlan/praxis-formulary-2026";
  private final CoverageService coverageService = mock(CoverageService.class);
  private MockRestServiceServer http;
  private FormularyService formulary;

  @BeforeEach
  void setUp() {
    var builder = RestClient.builder().baseUrl(PAYER);
    http = MockRestServiceServer.bindTo(builder).build();
    formulary =
        new FormularyService(
            coverageService,
            new PayerApiProperties(PAYER, "clinic", "test", "", Duration.ofSeconds(2), "praxis"),
            builder.build(),
            FHIR,
            Clock.fixed(Instant.parse("2026-06-12T00:00:00Z"), ZoneOffset.UTC));
  }

  @Test
  void looksUpEachDrugInThePatientsCurrentPlansPublicFormulary() throws IOException {
    cover("praxis", PLAN, null, null);
    expectPlan(plan(), resource("formulary/formulary", InsurancePlan.class));
    var item = resource("formulary/formulary-item", Basic.class);
    item.addExtension()
        .setUrl(STRUCTURE + "QuantityLimitDetail-extension")
        .addExtension("Description", new StringType("60 tablets per 30 days"));
    var unrelated = item.copy();
    unrelated
        .getExtensionByUrl(STRUCTURE + "FormularyReference-extension")
        .setValue(new Reference("InsurancePlan/other"));
    var drug = resource("formulary/formulary-drug", MedicationKnowledge.class);
    http.expect(requestTo(startsWith(PAYER + "/fhir/Basic?")))
        .andExpect(requestTo(not(containsString("member-secret"))))
        .andExpect(queryParam("formulary", "InsurancePlan%2Fpraxis-formulary-2026"))
        .andExpect(queryParam("subject:MedicationKnowledge.drug-name", "metformin"))
        .andExpect(queryParam("status", "active"))
        .andExpect(queryParam("_include", "Basic:subject"))
        .andExpect(headerDoesNotExist("Authorization"))
        .andRespond(success(item, unrelated, drug));

    var result = formulary.search("private-patient", "metformin");
    assertThat(result.planName()).isEqualTo(PLAN);
    assertThat(result.drugs())
        .containsExactly(
            new Drug(
                "metformin hydrochloride 500 MG Oral Tablet",
                List.of("Generic"),
                false,
                true,
                List.of("60 tablets per 30 days")));
    http.verify();
  }

  @Test
  void doesNotQueryThePayerWhenCoverageIsMissingForeignUnnamedFutureOrExpired() {
    assertThat(formulary.search("private-patient", "metformin").planName()).isNull();
    cover("another-payer", PLAN, null, null);
    assertThat(formulary.search("private-patient", "metformin").drugs()).isEmpty();
    cover("praxis", null, null, null);
    assertThat(formulary.search("private-patient", "metformin").drugs()).isEmpty();
    cover("praxis", PLAN, LocalDate.parse("2026-06-13"), null);
    assertThat(formulary.search("private-patient", "metformin").drugs()).isEmpty();
    cover("praxis", PLAN, null, LocalDate.parse("2026-06-11"));
    assertThat(formulary.search("private-patient", "metformin").planName()).isNull();
    http.verify();
  }

  @Test
  void countsCoverageDaysInTheClinicZoneRatherThanUtc() {
    TimeZone original = TimeZone.getDefault();
    ZoneId clinic =
        ZoneId.of(
            LocalTime.now(ZoneOffset.UTC).getHour() >= 12 ? "Pacific/Kiritimati" : "Etc/GMT+12");
    TimeZone.setDefault(TimeZone.getTimeZone(clinic));
    try {
      var builder = RestClient.builder().baseUrl(PAYER);
      http = MockRestServiceServer.bindTo(builder).build();
      var clinicFormulary =
          new FormularyService(
              coverageService,
              new PayerApiProperties(PAYER, "clinic", "test", "", Duration.ofSeconds(2), "praxis"),
              builder.build(),
              FHIR);
      LocalDate today = LocalDate.now(clinic);
      boolean aheadOfUtc = today.isAfter(LocalDate.now(ZoneOffset.UTC));
      cover("praxis", PLAN, aheadOfUtc ? today : null, aheadOfUtc ? null : today);
      expectPlan();

      clinicFormulary.search("private-patient", "metformin");
      http.verify();
    } finally {
      TimeZone.setDefault(original);
    }
  }

  @Test
  void doesNotUseAFormularyUnlinkedFromThePlan() throws IOException {
    cover("praxis", PLAN, null, null);
    var plan = plan();
    plan.getCoverage().clear();
    expectPlan(plan, resource("formulary/formulary", InsurancePlan.class));
    assertThat(formulary.search("private-patient", "metformin").planName()).isNull();
    http.verify();
  }

  @Test
  void reportsUnavailableForAPayerFailure() {
    cover("praxis", PLAN, null, null);
    http.expect(requestTo(startsWith(PAYER + "/fhir/InsurancePlan?")))
        .andRespond(withServiceUnavailable());
    assertThatThrownBy(() -> formulary.search("private-patient", "metformin"))
        .isInstanceOf(FormularyUnavailableException.class);
    http.verify();
  }

  @Test
  void rejectsNonSearchBundles() {
    cover("praxis", PLAN, null, null);
    http.expect(requestTo(startsWith(PAYER + "/fhir/InsurancePlan?")))
        .andRespond(
            withSuccess(
                "{\"resourceType\":\"Bundle\",\"type\":\"collection\"}",
                MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> formulary.search("private-patient", "metformin"))
        .isInstanceOf(FormularyUnavailableException.class);
    http.verify();
  }

  private void cover(String payer, String plan, LocalDate start, LocalDate end) {
    when(coverageService.findActiveCoverage("private-patient"))
        .thenReturn(
            new CoverageResponse(
                "cov",
                "private-patient",
                "org",
                payer,
                "Demo payer",
                "member-secret",
                plan,
                "active",
                start,
                end,
                "self"));
  }

  private InsurancePlan plan() throws IOException {
    return resource("plan-net/insurance-plan", InsurancePlan.class).setName(PLAN);
  }

  private void expectPlan(Resource... resources) {
    http.expect(requestTo(startsWith(PAYER + "/fhir/InsurancePlan?")))
        .andExpect(requestTo(not(containsString("private-patient"))))
        .andExpect(queryParam("name:exact", "Praxis%20Gold%20%26%20Family"))
        .andExpect(queryParam("_include", "InsurancePlan:formulary-coverage"))
        .andExpect(headerDoesNotExist("Authorization"))
        .andRespond(success(resources));
  }

  private static org.springframework.test.web.client.ResponseCreator success(
      Resource... resources) {
    var bundle = new Bundle().setType(Bundle.BundleType.SEARCHSET);
    for (Resource resource : resources) {
      bundle.addEntry().setResource(resource);
    }
    return withSuccess(
        FHIR.newJsonParser().encodeResourceToString(bundle), MediaType.APPLICATION_JSON);
  }

  private static <T extends Resource> T resource(String name, Class<T> type) throws IOException {
    try (var input = new ClassPathResource("fixtures/davinci/" + name + ".json").getInputStream()) {
      return FHIR.newJsonParser().parseResource(type, input);
    }
  }
}
