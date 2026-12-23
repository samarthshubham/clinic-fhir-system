package io.github.samarthshubham.clinic.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServiceUnavailable;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ca.uhn.fhir.context.FhirContext;
import io.github.samarthshubham.clinic.client.PayerApiException;
import io.github.samarthshubham.clinic.config.PayerApiProperties;
import io.github.samarthshubham.clinic.dto.CoverageResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.InsurancePlan;
import org.hl7.fhir.r4.model.Location;
import org.hl7.fhir.r4.model.Organization;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.Practitioner;
import org.hl7.fhir.r4.model.PractitionerRole;
import org.hl7.fhir.r4.model.Resource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class DirectoryServiceTest {
  private static final FhirContext FHIR = FhirContext.forR4Cached();

  private static final String PAYER = "http://payer.test";
  private final CoverageService coverageService = mock(CoverageService.class);
  private MockRestServiceServer http;
  private DirectoryService directory;

  @BeforeEach
  void setUp() {
    var builder = RestClient.builder().baseUrl(PAYER);
    http = MockRestServiceServer.bindTo(builder).build();
    directory =
        new DirectoryService(
            coverageService,
            new PayerApiProperties(PAYER, "clinic", "test", "", Duration.ofSeconds(2), "praxis"),
            builder.build(),
            FHIR);
  }

  @Test
  void usesOnlyPublicPlanAndNetworkSearchesForAPatientWithAConfiguredPayer() {
    cover("praxis", LocalDate.now().minusDays(1), null);
    var plan = resource("insurance-plan", InsurancePlan.class);
    var plans = bundle(plan);
    http.expect(requestTo(startsWith(PAYER + "/fhir/InsurancePlan?name:exact=")))
        .andExpect(queryParam("name:exact", "Praxis%20Gold%20PPO"))
        .andExpect(headerDoesNotExist("Authorization"))
        .andRespond(
            withSuccess(
                FHIR.newJsonParser().encodeResourceToString(plans), MediaType.APPLICATION_JSON));
    http.expect(requestTo(startsWith(PAYER + "/fhir/PractitionerRole?")))
        .andExpect(queryParam("network", "Organization%2Fpraxis-standard-network"))
        .andExpect(headerDoesNotExist("Authorization"))
        .andRespond(
            withSuccess(
                FHIR.newJsonParser().encodeResourceToString(directoryPage()),
                MediaType.APPLICATION_JSON));

    var result = directory.search("private-patient", "internal medicine", "Springfield");
    assertThat(result.planName()).isEqualTo("Praxis Gold PPO");
    assertThat(result.providers())
        .singleElement()
        .satisfies(
            row -> {
              assertThat(row.name()).isEqualTo("Aisha Patel, MD");
              assertThat(row.address()).contains("Springfield");
              assertThat(row.specialties()).containsExactly("Internal Medicine Physician");
            });
    http.verify();
  }

  @Test
  void doesNotQueryThePayerForMissingOtherPayerFutureOrExpiredCoverage() {
    assertThat(directory.search("private-patient", "", "").planName()).isNull();
    cover("another-payer", null, null);
    assertThat(directory.search("private-patient", "", "").providers()).isEmpty();
    cover("praxis", LocalDate.now().plusDays(3), null);
    assertThat(directory.search("private-patient", "", "").providers()).isEmpty();
    cover("praxis", null, LocalDate.now().minusDays(3));
    assertThat(directory.search("private-patient", "", "").providers()).isEmpty();
    http.verify();
  }

  @Test
  void coverageStartingTodayInTheClinicZoneIsActiveAfterLocalMidnight() {
    atHalfPastOneInIndia();
    cover("praxis", LocalDate.parse("2026-06-12"), null);
    expectPlanSearch(resource("insurance-plan", InsurancePlan.class));
    expectRolePage(0, directoryPage());

    assertThat(directory.search("private-patient", "", "").providers()).hasSize(1);
    http.verify();
  }

  @Test
  void coverageThatEndedYesterdayInTheClinicZoneIsInactiveAfterLocalMidnight() {
    atHalfPastOneInIndia();
    cover("praxis", null, LocalDate.parse("2026-06-11"));

    assertThat(directory.search("private-patient", "", "").planName()).isNull();
    http.verify();
  }

  @Test
  void aPlanEndingTodayIsStillOffered() {
    atHalfPastOneInIndia();
    cover("praxis", null, null);
    var plan = resource("insurance-plan", InsurancePlan.class);
    plan.getPeriod().setEndElement(new DateTimeType("2026-06-12"));
    plan.getPeriod().setStartElement(new DateTimeType("2026-01-01"));
    expectPlanSearch(plan);
    expectRolePage(0, directoryPage());

    assertThat(directory.search("private-patient", "", "").providers()).hasSize(1);
    http.verify();
  }

  @ParameterizedTest
  @CsvSource({
    "start, 2027, false",
    "start, 2026-07, false",
    "start, 2026-06, true",
    "end, 2025, false",
    "end, 2026-05, false",
    "end, 2026-06, true",
    "end, 2026, true"
  })
  void readsAPartialPlanDateAsItsWholeMonthOrYear(String bound, String date, boolean offered) {
    atHalfPastOneInIndia();
    cover("praxis", null, null);
    var plan = resource("insurance-plan", InsurancePlan.class);
    var period = new Period();
    if ("start".equals(bound)) {
      period.setStartElement(new DateTimeType(date));
    } else {
      period.setEndElement(new DateTimeType(date));
    }
    plan.setPeriod(period);
    expectPlanSearch(plan);
    if (offered) {
      expectRolePage(0, directoryPage());
    }

    assertThat(directory.search("private-patient", "", "").planName() != null).isEqualTo(offered);
    http.verify();
  }

  private void atHalfPastOneInIndia() {
    var builder = RestClient.builder().baseUrl(PAYER);
    http = MockRestServiceServer.bindTo(builder).build();
    directory =
        new DirectoryService(
            coverageService,
            new PayerApiProperties(PAYER, "clinic", "test", "", Duration.ofSeconds(2), "praxis"),
            builder.build(),
            FHIR,
            Clock.fixed(Instant.parse("2026-06-11T20:00:00Z"), ZoneId.of("Asia/Kolkata")));
  }

  @Test
  void reportsPayerFailure() {
    cover("praxis", null, null);
    http.expect(requestTo(startsWith(PAYER + "/fhir/InsurancePlan?")))
        .andRespond(withServiceUnavailable());
    assertThatThrownBy(() -> directory.search("private-patient", "", ""))
        .isInstanceOf(PayerApiException.class);
    http.verify();
  }

  @Test
  void aPlanWithoutNetworksDoesNotOfferInNetworkResults() {
    cover("praxis", null, null);
    var plan = resource("insurance-plan", InsurancePlan.class);
    plan.getNetwork().clear();
    http.expect(requestTo(startsWith(PAYER + "/fhir/InsurancePlan?")))
        .andRespond(
            withSuccess(
                FHIR.newJsonParser().encodeResourceToString(bundle(plan)),
                MediaType.APPLICATION_JSON));
    assertThat(directory.search("private-patient", "", "").planName()).isNull();
    http.verify();
  }

  private void cover(String payer, LocalDate start, LocalDate end) {
    when(coverageService.findActiveCoverage("private-patient"))
        .thenReturn(
            new CoverageResponse(
                "coverage",
                "private-patient",
                "payer",
                payer,
                "Payer",
                "private-member",
                "Praxis Gold PPO",
                "active",
                start,
                end,
                "self"));
  }

  @Test
  void followsTheOffsetEvenWhenThePageHasNoPublishedMatches() {
    var firstPage = bundle();
    firstPage.addLink().setRelation(Bundle.LINK_NEXT).setUrl("https://other.test/path?_offset=50");

    expectPlan();
    expectRolePage(0, firstPage);
    expectRolePage(50, directoryPage());

    assertThat(directory.search("private-patient", "", "").providers())
        .extracting(row -> row.name())
        .containsExactly("Aisha Patel, MD");
    http.verify();
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(
      strings = {"/fhir/PractitionerRole", "?_offset=0", "?_offset=bad", "?_offset=2&_offset=3"})
  void stopsWhenTheNextOffsetCannotAdvance(String nextUrl) {
    var page = directoryPage();
    page.addLink().setRelation(Bundle.LINK_NEXT).setUrl(nextUrl);
    expectPlan();
    expectRolePage(0, page);

    assertThat(directory.search("private-patient", "", "").providers()).hasSize(1);
    http.verify();
  }

  private void expectPlan() {
    cover("praxis", null, null);
    expectPlanSearch(resource("insurance-plan", InsurancePlan.class));
  }

  private void expectPlanSearch(InsurancePlan plan) {
    http.expect(requestTo(startsWith(PAYER + "/fhir/InsurancePlan?")))
        .andRespond(
            withSuccess(
                FHIR.newJsonParser().encodeResourceToString(bundle(plan)),
                MediaType.APPLICATION_JSON));
  }

  private void expectRolePage(int offset, Bundle page) {
    http.expect(requestTo(startsWith(PAYER + "/fhir/PractitionerRole?")))
        .andExpect(queryParam("_offset", Integer.toString(offset)))
        .andRespond(
            withSuccess(
                FHIR.newJsonParser().encodeResourceToString(page), MediaType.APPLICATION_JSON));
  }

  private static Bundle directoryPage() {
    return bundle(
        resource("practitioner-role-aisha", PractitionerRole.class),
        resource("practitioner", Practitioner.class),
        resource("location-clinic", Location.class),
        resource("organization-clinic", Organization.class));
  }

  private static Bundle bundle(Resource... resources) {
    var bundle = new Bundle().setType(Bundle.BundleType.SEARCHSET);
    for (Resource resource : resources) {
      var entry = bundle.addEntry().setResource(resource);
      entry
          .getSearch()
          .setMode(
              resource instanceof PractitionerRole || resources.length == 1
                  ? Bundle.SearchEntryMode.MATCH
                  : Bundle.SearchEntryMode.INCLUDE);
    }
    return bundle;
  }

  private static <T extends Resource> T resource(String name, Class<T> type) {
    try (var fixture =
        new ClassPathResource("fixtures/davinci/plan-net/" + name + ".json").getInputStream()) {
      return FHIR.newJsonParser().parseResource(type, fixture);
    } catch (java.io.IOException exception) {
      throw new java.io.UncheckedIOException(exception);
    }
  }
}
