package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.support.GoldenFhir.fixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import ca.uhn.fhir.rest.server.exceptions.UnclassifiedServerFailureException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import io.github.samarthshubham.payer.config.CrdProperties;
import io.github.samarthshubham.payer.config.PayerToPayerProperties;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Consent;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Organization;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Answers;

class MemberMatchServiceTest {
  private static final String NORTHWIND =
      "http://northwind-mutual.example/fhir/identifier/payer-id";
  private static final String MEMBER_SEARCH =
      "Patient?identifier="
          + URLEncoder.encode(
              "http://praxishealthplan.example/fhir/identifier/member-id|PHP-10002",
              StandardCharsets.UTF_8)
          + "&_count=2&_total=accurate";
  private static final String PARTNER_SEARCH =
      "Organization?identifier="
          + URLEncoder.encode(NORTHWIND + "|NWM01", StandardCharsets.UTF_8)
          + "&_count=2";
  private static final String CONSENT_SEARCH =
      "Consent?status=active&actor=Organization/northwind-mutual&_count=200";

  private final IGenericClient store = mock(IGenericClient.class, Answers.RETURNS_DEEP_STUBS);
  private final AuditEventService audits = mock(AuditEventService.class);
  private final MemberMatchService service =
      new MemberMatchService(
          store,
          new PayerToPayerProperties(
              Map.of("northwind-mutual", new PayerToPayerProperties.Partner(NORTHWIND, "NWM01"))),
          new CrdProperties(
              "Praxis Health Plan",
              List.of(
                  new CrdProperties.PayerIdentifier(
                      "http://praxishealthplan.example/fhir/identifier/payer-id", "PHP01")),
              List.of(),
              null,
              List.of()),
          audits,
          Clock.fixed(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC));
  private Parameters input;

  @BeforeEach
  void setUp() {
    input = fixture(Parameters.class, "pdex/member-match-in.json");
    var partner =
        new Organization().addIdentifier(new Identifier().setSystem(NORTHWIND).setValue("NWM01"));
    partner.setId("northwind-mutual");
    stub(PARTNER_SEARCH, partner);
    stub(MEMBER_SEARCH, member());
  }

  @Test
  void returnsTheMemberIdentifierAndAuditsTheMatch() {
    Parameters out = match("northwind-mutual");

    var identifier = (Identifier) out.getParameter("MemberIdentifier").getValue();
    assertThat(identifier.getValue()).isEqualTo("PHP-10002");
    assertThat(identifier.getType().getCodingFirstRep().getCode()).isEqualTo("UMB");
    assertThat(((Reference) out.getParameter("MemberId").getValue()).getReference())
        .isEqualTo("Patient/pm-ramon-10002");
    verify(audits).record(org.mockito.ArgumentMatchers.any());
  }

  @Test
  void requiresARegisteredPartnerOnFile() {
    assertThatThrownBy(() -> match("clinic-api")).isInstanceOf(ForbiddenOperationException.class);
    assertThatThrownBy(() -> match(null)).isInstanceOf(ForbiddenOperationException.class);
    stub(PARTNER_SEARCH);
    assertThatThrownBy(() -> match("northwind-mutual"))
        .isInstanceOf(ForbiddenOperationException.class);
  }

  @Test
  void requiresTheMemberPatientCoverageAndConsent() {
    assertThatThrownBy(
            () ->
                service.match(
                    "northwind-mutual", null, coverage("CoverageToMatch"), null, consent()))
        .isInstanceOf(UnprocessableEntityException.class);
    assertThatThrownBy(
            () ->
                service.match(
                    "northwind-mutual", patient(), coverage("CoverageToMatch"), null, null))
        .isInstanceOf(UnprocessableEntityException.class)
        .hasMessageContaining("Consent");
    verify(store, never()).update();
  }

  static Stream<Arguments> uncompliableConsents() {
    return Stream.of(
        consentChange("inactive", consent -> consent.setStatus(Consent.ConsentState.INACTIVE)),
        consentChange(
            "other scope", consent -> consent.getScope().getCodingFirstRep().setCode("adr")),
        consentChange("no disclosure category", consent -> consent.getCategory().clear()),
        consentChange(
            "unknown policy", consent -> consent.getPolicyFirstRep().setUri("urn:policy")),
        consentChange(
            "deny", consent -> consent.getProvision().setType(Consent.ConsentProvisionType.DENY)),
        consentChange(
            "other action",
            consent ->
                consent.getProvision().getActionFirstRep().getCodingFirstRep().setCode("access")),
        consentChange(
            "two actions", consent -> consent.getProvision().addAction().setText("collect")),
        consentChange(
            "expired",
            consent ->
                consent.getProvision().getPeriod().setEnd(java.sql.Date.valueOf("2026-11-30"))),
        consentChange(
            "not started",
            consent ->
                consent.getProvision().getPeriod().setStart(java.sql.Date.valueOf("2026-12-02"))),
        consentChange("open period", consent -> consent.getProvision().getPeriod().setEnd(null)),
        consentChange(
            "other source payer",
            consent ->
                consent
                    .getProvision()
                    .getActor()
                    .get(0)
                    .getReference()
                    .getIdentifier()
                    .setValue("X")),
        consentChange(
            "source without identifier",
            consent ->
                consent
                    .getProvision()
                    .getActor()
                    .get(0)
                    .setReference(new Reference("Organization/x"))),
        consentChange(
            "other recipient",
            consent ->
                consent
                    .getProvision()
                    .getActor()
                    .get(1)
                    .getReference()
                    .getIdentifier()
                    .setValue("X")),
        consentChange(
            "an extra recipient",
            consent ->
                consent
                    .getProvision()
                    .addActor(consent.getProvision().getActor().get(1).copy())
                    .getActor()
                    .get(2)
                    .setReference(new Reference("Organization/other-partner"))),
        consentChange("no recipient", consent -> consent.getProvision().getActor().remove(1)),
        consentChange(
            "other patient", consent -> consent.setPatient(new Reference("Patient/someone-else"))),
        consentChange("no patient", consent -> consent.setPatient(new Reference())));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("uncompliableConsents")
  void refusesAConsentThatCannotBeCompliedWith(String name, Consumer<Consent> change) {
    change.accept(consent());

    assertThatThrownBy(() -> match("northwind-mutual"))
        .isInstanceOf(UnprocessableEntityException.class)
        .hasMessageContaining("cannot be complied with");
    verify(store, never()).update();
  }

  @Test
  void acceptsASensitiveConsentAndAMemberPatientWithoutAnId() {
    consent().getPolicyFirstRep().setUri(MemberMatchService.SENSITIVE);
    patient().setId((String) null);

    assertThat(match("northwind-mutual").getParameter("MemberIdentifier")).isNotNull();
  }

  static Stream<Arguments> nonMatches() {
    return Stream.of(
        inputChange(
            "birth date", in -> patient(in).setBirthDateElement(new DateType("1958-09-29"))),
        inputChange("no birth date", in -> patient(in).setBirthDateElement(null)),
        inputChange("gender", in -> patient(in).setGender(AdministrativeGender.FEMALE)),
        inputChange("family name", in -> patient(in).getNameFirstRep().setFamily("Castello")),
        inputChange(
            "given name",
            in -> patient(in).getNameFirstRep().getGiven().getFirst().setValue("Raymond")),
        inputChange("no family name", in -> patient(in).getNameFirstRep().setFamily(null)),
        inputChange(
            "another payer's coverage",
            in -> coverage(in, "CoverageToMatch").getPayorFirstRep().getIdentifier().setValue("X")),
        inputChange(
            "no member id",
            in -> coverage(in, "CoverageToMatch").setIdentifier(List.of()).setSubscriberId(null)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("nonMatches")
  void refusesWhenNoUniqueMemberMatches(String name, Consumer<Parameters> change) {
    change.accept(input);

    assertThatThrownBy(() -> match("northwind-mutual"))
        .isInstanceOf(UnprocessableEntityException.class)
        .hasMessageContaining("No unique member");
  }

  @Test
  void refusesAmbiguousOrForeignDirectoryResults() {
    stub(MEMBER_SEARCH, member(), member());
    assertThatThrownBy(() -> match("northwind-mutual"))
        .isInstanceOf(UnprocessableEntityException.class);
    var renumbered = member();
    renumbered.getIdentifierFirstRep().setValue("PHP-10003");
    stub(MEMBER_SEARCH, renumbered);
    assertThatThrownBy(() -> match("northwind-mutual"))
        .isInstanceOf(UnprocessableEntityException.class);
  }

  @Test
  void matchesOnTheSubscriberIdWhenTheCoverageHasNoMemberIdentifier() {
    coverage(input, "CoverageToMatch").setIdentifier(List.of());

    assertThat(match("northwind-mutual").getParameter("MemberId")).isNotNull();
  }

  @Test
  void refusesACoverageToLinkFromAnotherPayer() {
    coverage(input, "CoverageToLink").getPayorFirstRep().getIdentifier().setValue("X");

    assertThatThrownBy(() -> match("northwind-mutual"))
        .isInstanceOf(UnprocessableEntityException.class)
        .hasMessageContaining("CoverageToLink");
  }

  @Test
  void reportsAnUnavailableDirectory() {
    when(store.search().byUrl(MEMBER_SEARCH).returnBundle(Bundle.class).execute())
        .thenThrow(new InternalErrorException("down"));

    assertThatThrownBy(() -> match("northwind-mutual"))
        .isInstanceOf(UnclassifiedServerFailureException.class)
        .hasMessageContaining("unavailable");
  }

  @Test
  void cohortHoldsCurrentConsentsForThisPartnerAndFlagsNonSensitiveOnes() {
    var regular = storedConsent("Patient/a");
    var sensitive = storedConsent("Patient/b");
    sensitive.getPolicyFirstRep().setUri(MemberMatchService.SENSITIVE);
    var expired = storedConsent("Patient/c");
    expired.getProvision().getPeriod().setEnd(java.sql.Date.valueOf("2026-11-01"));
    var otherPartner = storedConsent("Patient/d");
    otherPartner.getProvision().getActor().get(1).getReference().setReference("Organization/x");
    stub(CONSENT_SEARCH, regular, sensitive, expired, otherPartner);

    var cohort = service.consentedCohort("northwind-mutual");

    assertThat(cohort.members()).containsExactlyInAnyOrder("Patient/a", "Patient/b");
    assertThat(cohort.nonSensitiveOnly()).containsExactly("Patient/a");
    assertThat(cohort.key()).isEqualTo("Patient");
  }

  @Test
  void cohortReadsEveryPageOfConsents() {
    var first = new Bundle().setType(Bundle.BundleType.SEARCHSET);
    first.addEntry().setResource(storedConsent("Patient/a"));
    first.addLink().setRelation(Bundle.LINK_NEXT).setUrl("next");
    var second = new Bundle().setType(Bundle.BundleType.SEARCHSET);
    second.addEntry().setResource(storedConsent("Patient/b"));
    when(store.search().byUrl(CONSENT_SEARCH).returnBundle(Bundle.class).execute())
        .thenReturn(first);
    when(store.loadPage().next(first).execute()).thenReturn(second);

    assertThat(service.consentedCohort("northwind-mutual").members())
        .containsExactlyInAnyOrder("Patient/a", "Patient/b");
  }

  @Test
  void recordsTheConsentWithOnlyThePartnerAsLiteralRecipient() {
    consent()
        .getProvision()
        .getActor()
        .get(0)
        .setReference(
            new Reference("Organization/other-partner")
                .setIdentifier(
                    new Identifier()
                        .setSystem("http://praxishealthplan.example/fhir/identifier/payer-id")
                        .setValue("PHP01")));

    match("northwind-mutual");

    var stored =
        org.mockito.ArgumentCaptor.forClass(org.hl7.fhir.instance.model.api.IBaseResource.class);
    verify(store.update()).resource(stored.capture());
    var actors = ((Consent) stored.getValue()).getProvision().getActor();
    assertThat(actors.get(0).getReference().hasReference()).isFalse();
    assertThat(actors.get(1).getReference().getReference())
        .isEqualTo("Organization/northwind-mutual");
  }

  @Test
  void partnerRequiresItsPayerIdentifier() {
    assertThatThrownBy(() -> new PayerToPayerProperties.Partner(NORTHWIND, " "))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PayerToPayerProperties.Partner(null, "NWM01"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(new PayerToPayerProperties(null).partner("northwind-mutual")).isEmpty();
  }

  private Parameters match(String client) {
    return service.match(
        client, patient(), coverage("CoverageToMatch"), coverage("CoverageToLink"), consent());
  }

  private Consent storedConsent(String patient) {
    var consent = consent().copy().setPatient(new Reference(patient));
    consent
        .getProvision()
        .getActor()
        .get(1)
        .getReference()
        .setReference("Organization/northwind-mutual");
    return consent;
  }

  private Patient patient() {
    return patient(input);
  }

  private static Patient patient(Parameters in) {
    return (Patient) in.getParameter("MemberPatient").getResource();
  }

  private Coverage coverage(String name) {
    return coverage(input, name);
  }

  private static Coverage coverage(Parameters in, String name) {
    return (Coverage) in.getParameter(name).getResource();
  }

  private Consent consent() {
    return (Consent) input.getParameter("Consent").getResource();
  }

  private static Patient member() {
    var member =
        new Patient()
            .addIdentifier(
                new Identifier()
                    .setSystem("http://praxishealthplan.example/fhir/identifier/member-id")
                    .setValue("PHP-10002"))
            .setBirthDateElement(new DateType("1958-09-30"))
            .setGender(AdministrativeGender.MALE);
    member.addName().setFamily("CASTILLO").addGiven("Ramon").addGiven("Luis");
    member.setId("pm-ramon-10002");
    return member;
  }

  private void stub(String url, Resource... resources) {
    var bundle = new Bundle().setType(Bundle.BundleType.SEARCHSET);
    for (Resource resource : resources) {
      bundle.addEntry().setResource(resource);
    }
    when(store.search().byUrl(url).returnBundle(Bundle.class).execute()).thenReturn(bundle);
  }

  private static Arguments consentChange(String name, Consumer<Consent> change) {
    return Arguments.of(name, change);
  }

  private static Arguments inputChange(String name, Consumer<Parameters> change) {
    return Arguments.of(name, change);
  }
}
