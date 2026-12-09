package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.UnclassifiedServerFailureException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import io.github.samarthshubham.payer.config.CrdProperties;
import io.github.samarthshubham.payer.config.PayerToPayerProperties;
import io.github.samarthshubham.payer.mapper.MemberMapper;
import io.github.samarthshubham.payer.mapper.PageMapper;
import io.github.samarthshubham.payer.service.AuditEventService.InteropAudit;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Consent;
import org.hl7.fhir.r4.model.Consent.provisionActorComponent;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Organization;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.springframework.stereotype.Service;

/** HRex {@code $member-match} for Payer-to-Payer exchange, and the consents it records. */
@Service
public class MemberMatchService {
  public static final String OUT_PROFILE =
      "http://hl7.org/fhir/us/davinci-hrex/StructureDefinition/hrex-parameters-member-match-out";
  static final String CONSENT_POLICY =
      "http://hl7.org/fhir/us/davinci-hrex/StructureDefinition-hrex-consent.html#";
  static final String REGULAR = CONSENT_POLICY + "regular";
  static final String SENSITIVE = CONSENT_POLICY + "sensitive";
  private static final String MEMBER_IDENTIFIER_TYPE =
      "http://hl7.org/fhir/us/davinci-hrex/CodeSystem/hrex-temp";
  private static final String PARTICIPANT_TYPE =
      "http://terminology.hl7.org/CodeSystem/provenance-participant-type";
  private static final String PARTICIPATION_TYPE =
      "http://terminology.hl7.org/CodeSystem/v3-ParticipationType";
  private static final int MAX_CONSENTS = 1000;

  private final IGenericClient store;
  private final PayerToPayerProperties registrations;
  private final CrdProperties payer;
  private final AuditEventService audits;
  private final Clock clock;

  public MemberMatchService(
      IGenericClient store,
      PayerToPayerProperties registrations,
      CrdProperties payer,
      AuditEventService audits,
      Clock clock) {
    this.store = store;
    this.registrations = registrations;
    this.payer = payer;
    this.audits = audits;
    this.clock = clock;
  }

  public Parameters match(
      String clientId,
      Patient memberPatient,
      Coverage coverageToMatch,
      Coverage coverageToLink,
      Consent consent) {
    var partner = partner(clientId);
    if (memberPatient == null || coverageToMatch == null) {
      throw unprocessable("MemberPatient and CoverageToMatch are required");
    }
    if (consent == null) {
      throw unprocessable("Payer-to-Payer member match requires the member's Consent");
    }
    requireCompliable(consent, memberPatient, partner);
    if (coverageToLink != null
        && !payors(coverageToLink).allMatch(id -> partner.is(id.getSystem(), id.getValue()))) {
      throw unprocessable("CoverageToLink must name the requesting payer");
    }
    Patient member = uniqueMember(memberPatient, coverageToMatch);
    String patientId = member.getIdElement().getIdPart();
    Organization recipient = partnerOrganization(partner);
    record(consent, patientId, recipient);
    audits.record(
        new InteropAudit(
            "Patient/$member-match", null, clientId, 200, List.of("Patient/" + patientId)));
    var out = new Parameters();
    out.getMeta().addProfile(OUT_PROFILE);
    out.addParameter()
        .setName("MemberIdentifier")
        .setValue(
            new Identifier()
                .setType(new CodeableConcept(new Coding(MEMBER_IDENTIFIER_TYPE, "UMB", null)))
                .setSystem(MemberMapper.MEMBER_ID_SYSTEM)
                .setValue(MemberMapper.memberId(member))
                .setAssigner(new Reference().setDisplay(payer.payerName())));
    out.addParameter().setName("MemberId").setValue(new Reference("Patient/" + patientId));
    return out;
  }

  /** Members with a current consent naming this partner payer as the recipient. */
  public ExportCohort consentedCohort(String clientId) {
    var recipient = partnerOrganization(partner(clientId));
    Bundle consents =
        search("Consent?status=active&actor=" + reference(recipient) + "&_count=" + MAX_CONSENTS);
    if (consents.getLink(Bundle.LINK_NEXT) != null) {
      throw new UnclassifiedServerFailureException(503, "Too many Payer-to-Payer consents");
    }
    Set<String> members = new HashSet<>();
    Set<String> nonSensitiveOnly = new HashSet<>();
    for (Consent consent : PageMapper.resources(consents, Consent.class)) {
      if (current(consent) && recipients(consent).anyMatch(recipient(recipient))) {
        String member = consent.getPatient().getReference();
        members.add(member);
        if (!SENSITIVE.equals(policy(consent))) {
          nonSensitiveOnly.add(member);
        }
      }
    }
    return new ExportCohort("Patient", "Patient/$export", members, nonSensitiveOnly);
  }

  private PayerToPayerProperties.Partner partner(String clientId) {
    return registrations
        .partner(clientId)
        .orElseThrow(() -> new ForbiddenOperationException("Payer-to-Payer registration required"));
  }

  private void requireCompliable(
      Consent consent, Patient memberPatient, PayerToPayerProperties.Partner partner) {
    boolean compliable =
        consent.getStatus() == Consent.ConsentState.ACTIVE
            && coded(
                consent.getScope(),
                "http://terminology.hl7.org/CodeSystem/consentscope",
                "patient-privacy")
            && consent.getCategory().stream()
                .anyMatch(
                    category ->
                        coded(
                            category, "http://terminology.hl7.org/CodeSystem/v3-ActCode", "IDSCL"))
            && (REGULAR.equals(policy(consent)) || SENSITIVE.equals(policy(consent)))
            && consent.getProvision().getType() == Consent.ConsentProvisionType.PERMIT
            && consent.getProvision().getAction().size() == 1
            && coded(
                consent.getProvision().getActionFirstRep(),
                "http://terminology.hl7.org/CodeSystem/consentaction",
                "disclose")
            && current(consent)
            && actors(consent, PARTICIPANT_TYPE, "performer")
                .map(provisionActorComponent::getReference)
                .anyMatch(
                    source ->
                        source.hasIdentifier()
                            && payer.isOurPayer(
                                source.getIdentifier().getSystem(),
                                source.getIdentifier().getValue()))
            && recipients(consent).anyMatch(identifies(partner))
            && consentFor(consent, memberPatient);
    if (!compliable) {
      throw unprocessable("The Consent request cannot be complied with");
    }
  }

  private Patient uniqueMember(Patient requested, Coverage coverage) {
    String memberId =
        coverage.getIdentifier().stream()
            .filter(identifier -> MemberMapper.MEMBER_ID_SYSTEM.equals(identifier.getSystem()))
            .map(Identifier::getValue)
            .findFirst()
            .orElse(coverage.getSubscriberId());
    if (memberId == null
        || memberId.isBlank()
        || !payors(coverage).allMatch(id -> payer.isOurPayer(id.getSystem(), id.getValue()))
        || !requested.hasBirthDate()) {
      throw noMatch();
    }
    Bundle result =
        search(
            "Patient?identifier="
                + token(MemberMapper.MEMBER_ID_SYSTEM, memberId)
                + "&_count=2&_total=accurate");
    var members = PageMapper.resources(result, Patient.class);
    if (members.size() != 1 || (result.hasTotal() && result.getTotal() != 1)) {
      throw noMatch();
    }
    Patient member = members.getFirst();
    if (!memberId.equals(MemberMapper.memberId(member))
        || !Objects.equals(
            MemberMapper.date(member.getBirthDateElement()),
            MemberMapper.date(requested.getBirthDateElement()))
        || (requested.hasGender()
            && member.hasGender()
            && requested.getGender() != member.getGender())
        || requested.getName().stream().noneMatch(name -> sameName(name, member.getName()))
        || !member.getIdElement().getIdPart().matches("[A-Za-z0-9.-]{1,64}")) {
      throw noMatch();
    }
    return member;
  }

  private Organization partnerOrganization(PayerToPayerProperties.Partner partner) {
    Bundle result =
        search(
            "Organization?identifier="
                + token(partner.payerIdentifierSystem(), partner.payerIdentifier())
                + "&_count=2");
    var organizations = PageMapper.resources(result, Organization.class);
    if (organizations.size() != 1) {
      throw new ForbiddenOperationException("The partner payer is not on file");
    }
    return organizations.getFirst();
  }

  private void record(Consent consent, String patientId, Organization recipient) {
    Consent stored = consent.copy();
    stored.setId((String) null);
    stored.setMeta(null);
    Reference member = new Reference("Patient/" + patientId);
    stored.setPatient(member);
    stored.setPerformer(List.of(member.copy()));
    recipients(stored)
        .filter(identifies(recipient))
        .forEach(reference -> reference.setReference(reference(recipient)));
    fromStore(
        () ->
            store
                .update()
                .resource(stored)
                .conditionalByUrl(
                    "Consent?patient=" + member.getReference() + "&actor=" + reference(recipient))
                .execute());
  }

  private static boolean consentFor(Consent consent, Patient memberPatient) {
    String patient = consent.getPatient().getReference();
    return patient != null
        && (!memberPatient.getIdElement().hasIdPart()
            || patient.equals("Patient/" + memberPatient.getIdElement().getIdPart()));
  }

  private boolean current(Consent consent) {
    var period = consent.getProvision().getPeriod();
    Date now = Date.from(clock.instant());
    return period.hasStart()
        && period.hasEnd()
        && !now.before(period.getStart())
        && !now.after(period.getEnd());
  }

  private static String policy(Consent consent) {
    return consent.getPolicy().stream()
        .map(Consent.ConsentPolicyComponent::getUri)
        .filter(uri -> uri != null && uri.startsWith(CONSENT_POLICY))
        .findFirst()
        .orElse(null);
  }

  private static Stream<provisionActorComponent> actors(
      Consent consent, String system, String code) {
    return consent.getProvision().getActor().stream()
        .filter(actor -> coded(actor.getRole(), system, code));
  }

  private static Stream<Reference> recipients(Consent consent) {
    return actors(consent, PARTICIPATION_TYPE, "IRCP").map(provisionActorComponent::getReference);
  }

  private static Predicate<Reference> identifies(PayerToPayerProperties.Partner partner) {
    return reference ->
        reference.hasIdentifier()
            && partner.is(
                reference.getIdentifier().getSystem(), reference.getIdentifier().getValue());
  }

  private static Predicate<Reference> identifies(Organization organization) {
    return reference ->
        reference.hasIdentifier()
            && organization.getIdentifier().stream()
                .anyMatch(
                    identifier ->
                        Objects.equals(
                                identifier.getSystem(), reference.getIdentifier().getSystem())
                            && Objects.equals(
                                identifier.getValue(), reference.getIdentifier().getValue()));
  }

  private static Predicate<Reference> recipient(Organization organization) {
    String id = reference(organization);
    return reference -> id.equals(reference.getReference());
  }

  private static String reference(Organization organization) {
    return "Organization/" + organization.getIdElement().getIdPart();
  }

  private static String token(String system, String value) {
    return URLEncoder.encode(system + "|" + value, StandardCharsets.UTF_8);
  }

  private Bundle search(String url) {
    return fromStore(() -> store.search().byUrl(url).returnBundle(Bundle.class).execute());
  }

  private static Stream<Identifier> payors(Coverage coverage) {
    return coverage.getPayor().stream()
        .filter(Reference::hasIdentifier)
        .map(Reference::getIdentifier);
  }

  private static boolean sameName(HumanName requested, List<HumanName> names) {
    return requested.hasFamily()
        && names.stream()
            .anyMatch(
                name ->
                    requested.getFamily().equalsIgnoreCase(name.getFamily())
                        && requested.getGiven().stream()
                            .allMatch(
                                given ->
                                    name.getGiven().stream()
                                        .anyMatch(
                                            ours ->
                                                ours.getValue()
                                                    .equalsIgnoreCase(given.getValue()))));
  }

  private static boolean coded(CodeableConcept concept, String system, String code) {
    return concept.getCoding().stream()
        .anyMatch(coding -> system.equals(coding.getSystem()) && code.equals(coding.getCode()));
  }

  private static UnprocessableEntityException noMatch() {
    return unprocessable("No unique member matches the demographics and coverage");
  }

  private static UnprocessableEntityException unprocessable(String message) {
    return new UnprocessableEntityException(message);
  }

  private static <T> T fromStore(Supplier<T> call) {
    try {
      return call.get();
    } catch (BaseServerResponseException e) {
      throw new UnclassifiedServerFailureException(503, "Payer member directory is unavailable");
    }
  }
}
