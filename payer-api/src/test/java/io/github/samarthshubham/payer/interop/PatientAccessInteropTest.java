package io.github.samarthshubham.payer.interop;

import static io.github.samarthshubham.payer.support.GoldenFhir.fixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.samarthshubham.payer.service.AuditEventService;
import io.github.samarthshubham.payer.service.AuditEventService.InteropAudit;
import io.github.samarthshubham.payer.service.TokenService;
import io.github.samarthshubham.payer.support.TestAuth;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CapabilityStatement;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.ExplanationOfBenefit;
import org.hl7.fhir.r4.model.MedicationDispense;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Answers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PatientAccessInteropTest {
  static final String MEMBER = "gerald-horton";
  static final String OTHER = "second-member";
  static final FhirContext FHIR = FhirContext.forR4Cached();
  @LocalServerPort int port;
  @Autowired TokenService tokens;
  @Autowired ObjectMapper mapper;

  @MockitoBean(answers = Answers.RETURNS_DEEP_STUBS)
  IGenericClient store;

  @MockitoBean AuditEventService audit;

  static Stream<Resource> records() {
    var patient = new Reference("Patient/" + MEMBER);
    return Stream.of(
            new Patient().setId("Patient/" + MEMBER),
            new Coverage().setBeneficiary(patient),
            new Encounter().setSubject(patient),
            new Condition().setSubject(patient),
            new Observation().setSubject(patient),
            new MedicationDispense().setSubject(patient),
            fixture(ExplanationOfBenefit.class, "pdex/professional-claim-eob.json"),
            fixture(ExplanationOfBenefit.class, "pdex/prior-authorization-eob.json"))
        .map(
            resource ->
                resource.hasId()
                    ? resource
                    : resource.setId(resource.fhirType() + "/member-record"));
  }

  @ParameterizedTest
  @MethodSource("records")
  void scopesReadsAndSearchesToTheAuthenticatedMember(Resource resource) throws Exception {
    String type = resource.fhirType();
    String id = resource.getIdElement().getIdPart();
    String path = "/fhir/" + type;
    doReturn(resource).when(store).read(resource.getClass(), id);
    var bundle = new Bundle().setType(Bundle.BundleType.SEARCHSET).setTotal(1);
    bundle.addEntry().setResource(resource);
    when(store.search().byUrl(anyString()).returnBundle(Bundle.class).execute()).thenReturn(bundle);

    assertThat(get(path + "/" + id, member(MEMBER)).statusCode()).isEqualTo(200);
    assertThat(get(path + "/" + id, member(OTHER)).statusCode()).isEqualTo(403);
    var search = get(path, member(MEMBER));
    assertThat(search.statusCode()).as(search.body()).isEqualTo(200);
    assertThat(
            FHIR.newJsonParser()
                .parseResource(Bundle.class, search.body())
                .getEntryFirstRep()
                .getResource()
                .getIdElement()
                .getIdPart())
        .isEqualTo(id);
    assertThat(get(path, member(OTHER)).statusCode()).isEqualTo(403);
    String predicate = type.equals("Patient") ? "_id=" : "patient=Patient%2F";
    verify(store.search()).byUrl(contains(predicate + MEMBER));
    verify(store.search()).byUrl(contains(predicate + OTHER));
    verify(audit, timeout(2000))
        .record(
            new InteropAudit(
                type + "/read", null, TestAuth.CLIENT_ID, 200, List.of("Patient/" + MEMBER)));
    verify(audit, timeout(2000))
        .record(
            new InteropAudit(
                type + "/read", null, TestAuth.CLIENT_ID, 403, List.of("Patient/" + OTHER)));
    verify(audit, timeout(2000))
        .record(
            new InteropAudit(
                type + "/search-type",
                null,
                TestAuth.CLIENT_ID,
                200,
                List.of("Patient/" + MEMBER)));
    verify(audit, timeout(2000))
        .record(
            new InteropAudit(
                type + "/search-type", null, TestAuth.CLIENT_ID, 403, List.of("Patient/" + OTHER)));
  }

  @Test
  void searchesVersionQualifiedBenefitsByTheirCanonicalProfile() throws Exception {
    var eob = fixture(ExplanationOfBenefit.class, "pdex/professional-claim-eob.json");
    String versioned = eob.getMeta().getProfile().getFirst().getValue();
    String canonical = versioned.substring(0, versioned.indexOf('|'));
    var bundle = new Bundle().setType(Bundle.BundleType.SEARCHSET);
    bundle.addEntry().setResource(eob);
    String expanded =
        "_profile=" + URLEncoder.encode(canonical + "," + versioned, StandardCharsets.UTF_8);
    when(store.search().byUrl(contains(expanded)).returnBundle(Bundle.class).execute())
        .thenReturn(bundle);

    String query = URLEncoder.encode(canonical, StandardCharsets.UTF_8);
    var response = get("/fhir/ExplanationOfBenefit?_profile=" + query, member(MEMBER));
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(FHIR.newJsonParser().parseResource(Bundle.class, response.body()).getEntry())
        .singleElement()
        .satisfies(
            entry ->
                assertThat(entry.getResource().getIdElement().getIdPart())
                    .isEqualTo(eob.getIdElement().getIdPart()));
  }

  @Test
  void externalSearchLinksKeepTheScopeAndFiltersAcrossPages() throws Exception {
    var bundle = new Bundle().setType(Bundle.BundleType.SEARCHSET).setTotal(2);
    bundle
        .addEntry()
        .setResource(
            new Observation()
                .setSubject(new Reference("Patient/" + MEMBER))
                .setId("Observation/first"));
    bundle.addLink().setRelation("next").setUrl("http://payer-hapi/fhir?_getpages=internal");
    when(store.search().byUrl(anyString()).returnBundle(Bundle.class).execute())
        .thenReturn(bundle, new Bundle().setType(Bundle.BundleType.SEARCHSET));
    var response = get("/fhir/Observation?status=final&_count=1", member(MEMBER));
    var next =
        FHIR.newJsonParser().parseResource(Bundle.class, response.body()).getLink("next").getUrl();
    assertThat(next)
        .startsWith(base() + "/fhir/Observation?")
        .contains("status=final", "_offset=1");
    var second = get(next.substring(base().length()), member(MEMBER));
    assertThat(second.statusCode()).isEqualTo(200);
    assertThat(FHIR.newJsonParser().parseResource(Bundle.class, second.body()).getLink("previous"))
        .isNotNull();
    verify(store.search(), times(2)).byUrl(contains("patient=Patient%2F" + MEMBER));
  }

  @Test
  void revIncludesOnlyProvenanceWhoseTargetsTheMemberMayRead() throws Exception {
    var ownCoverage = new Coverage().setBeneficiary(new Reference("Patient/" + MEMBER));
    ownCoverage.setId("Coverage/own-coverage");
    var otherCoverage = new Coverage().setBeneficiary(new Reference("Patient/" + OTHER));
    otherCoverage.setId("Coverage/other-coverage");
    when(store.read().resource("Coverage").withId("own-coverage").execute())
        .thenReturn(ownCoverage);
    when(store.read().resource("Coverage").withId("other-coverage").execute())
        .thenReturn(otherCoverage);
    var bundle = new Bundle().setType(Bundle.BundleType.SEARCHSET).setTotal(1);
    bundle.addEntry().setResource(new Patient().setId("Patient/" + MEMBER));
    for (var provenance :
        List.of(
            provenance("member-only", "Patient/" + MEMBER),
            provenance("member-and-own-coverage", "Patient/" + MEMBER, "Coverage/own-coverage"),
            provenance("member-and-other-coverage", "Patient/" + MEMBER, "Coverage/other-coverage"),
            provenance("other-member", "Patient/" + OTHER))) {
      bundle.addEntry().setResource(provenance).getSearch().setMode(Bundle.SearchEntryMode.INCLUDE);
    }
    when(store
            .search()
            .byUrl(contains("_revinclude=Provenance%3Atarget"))
            .returnBundle(Bundle.class)
            .execute())
        .thenReturn(bundle);

    var response = get("/fhir/Patient?_revinclude=Provenance:target", member(MEMBER));

    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    var entries = FHIR.newJsonParser().parseResource(Bundle.class, response.body()).getEntry();
    assertThat(entries)
        .filteredOn(entry -> entry.getSearch().getMode() == Bundle.SearchEntryMode.MATCH)
        .extracting(entry -> entry.getResource().getIdElement().getIdPart())
        .containsExactly(MEMBER);
    assertThat(entries)
        .filteredOn(entry -> entry.getSearch().getMode() == Bundle.SearchEntryMode.INCLUDE)
        .extracting(entry -> entry.getResource().getIdElement().getIdPart())
        .containsExactly("member-only", "member-and-own-coverage");
  }

  @Test
  void refusesOtherReverseInclusions() throws Exception {
    assertThat(get("/fhir/Patient?_revinclude=Provenance:agent", member(MEMBER)).statusCode())
        .isEqualTo(400);
    assertThat(get("/fhir/Coverage?_revinclude=Provenance:target", member(MEMBER)).statusCode())
        .isEqualTo(400);
  }

  @Test
  void declaresTheProvenanceReverseInclusionOnPatient() throws Exception {
    var metadata =
        FHIR.newJsonParser()
            .parseResource(CapabilityStatement.class, get("/fhir/metadata", null).body());
    assertThat(metadata.getRestFirstRep().getResource())
        .filteredOn(resource -> resource.getType().equals("Patient"))
        .singleElement()
        .satisfies(
            patient ->
                assertThat(patient.getSearchRevInclude())
                    .extracting(StringType::getValue)
                    .containsExactly("Provenance:target"));
  }

  private static Provenance provenance(String id, String... targets) {
    var provenance = new Provenance();
    provenance.setId("Provenance/" + id);
    for (String target : targets) provenance.addTarget(new Reference(target));
    return provenance;
  }

  @Test
  void missingCredentialAndSystemScopeAreAudited() throws Exception {
    assertThat(get("/fhir/Coverage", null).statusCode()).isEqualTo(401);
    verify(audit, timeout(2000))
        .record(new InteropAudit("Coverage/search-type", null, null, 401, List.of()));
    String system =
        tokens.issueSystemToken(TestAuth.CLIENT_ID, List.of("system/Coverage.rs")).accessToken();
    assertThat(get("/fhir/Coverage", system).statusCode()).isEqualTo(403);
    assertThat(get("/fhir/Coverage?_include=Coverage:payor", member(MEMBER)).statusCode())
        .isEqualTo(400);
  }

  @Test
  void publishesDiscoveryAndMemberResourceProfiles() throws Exception {
    var doc = get("/fhir/.well-known/smart-configuration", null);
    assertThat(doc.statusCode()).isEqualTo(200);
    var smart = mapper.readTree(doc.body());
    assertThat(smart.path("token_endpoint").asText()).isEqualTo(TestAuth.TOKEN_URL.toString());
    assertThat(smart.path("scopes_supported").toString()).contains("patient/*.rs");
    var metadata =
        FHIR.newJsonParser()
            .parseResource(CapabilityStatement.class, get("/fhir/metadata", null).body());
    var types = metadata.getRestFirstRep().getResource();
    records()
        .map(Resource::fhirType)
        .distinct()
        .forEach(
            name ->
                assertThat(types)
                    .anySatisfy(
                        type -> {
                          assertThat(type.getType()).isEqualTo(name);
                          assertThat(type.getSupportedProfile()).isNotEmpty();
                          assertThat(type.getInteraction())
                              .extracting(i -> i.getCode().toCode())
                              .contains("read", "search-type");
                        }));
  }

  private String member(String id) {
    return tokens.issueMemberToken(TestAuth.CLIENT_ID, id).accessToken();
  }

  private String base() {
    return "http://localhost:" + port;
  }

  private HttpResponse<String> get(String path, String token) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create(base() + path)).header("Accept", "application/fhir+json");
    if (token != null) request.header("Authorization", "Bearer " + token);
    return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
  }
}
