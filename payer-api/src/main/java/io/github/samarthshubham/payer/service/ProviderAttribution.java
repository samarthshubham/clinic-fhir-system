package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.UnclassifiedServerFailureException;
import io.github.samarthshubham.payer.config.ProviderAccessProperties;
import java.time.Clock;
import java.util.Date;
import java.util.Set;
import java.util.stream.Collectors;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Group;
import org.hl7.fhir.r4.model.OrganizationAffiliation;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Reference;
import org.springframework.stereotype.Service;

@Service
public class ProviderAttribution {
  public static final String PROFILE =
      "http://hl7.org/fhir/us/davinci-pdex/StructureDefinition/pdex-provider-group";
  static final String ATR_STATUS =
      "http://hl7.org/fhir/us/davinci-atr/StructureDefinition/ext-attributionListStatus";
  private static final String ATR_CONTRACT =
      "http://hl7.org/fhir/us/davinci-atr/StructureDefinition/ext-contractValidityPeriod";
  private static final String ATTRIBUTED_PROVIDER =
      "http://hl7.org/fhir/us/davinci-atr/StructureDefinition/ext-attributedProvider";
  private static final String GROUP_CODE_SYSTEM =
      "http://hl7.org/fhir/us/davinci-pdex/CodeSystem/PdexMemberAttributionCS";
  static final String OPT_OUT_GROUP = "provider-sharing-opt-outs";
  static final String OPT_OUT_COUNT =
      "http://hl7.org/fhir/us/davinci-pdex/StructureDefinition/base-ext-members-opted-out";

  private final IGenericClient store;
  private final ProviderAccessProperties properties;
  private final Clock clock;

  public ProviderAttribution(
      IGenericClient store, ProviderAccessProperties properties, Clock clock) {
    this.store = store;
    this.properties = properties;
    this.clock = clock;
  }

  public String groupId(String clientId) {
    return registration(clientId).groupId();
  }

  public Group authorizedGroup(String clientId, String groupId) {
    var registration = registration(clientId);
    if (!registration.groupId().equals(groupId)) {
      throw forbidden();
    }
    String organization = "Organization/" + registration.organizationId();
    Date now = Date.from(clock.instant());
    Group source = readGroup(groupId);
    if (!usable(source, now)
        || source.getCharacteristic().stream()
            .noneMatch(
                characteristic ->
                    !characteristic.getExclude()
                        && characteristic
                            .getCode()
                            .hasCoding(GROUP_CODE_SYSTEM, "pdexprovidergroup")
                        && current(characteristic.getPeriod(), now)
                        && characteristic.getValue() instanceof Reference reference
                        && organization.equals(reference.getReference()))
        || !inNetwork(organization, source.getManagingEntity().getReference(), now)) {
      throw forbidden();
    }
    Group optedOut = readGroup(OPT_OUT_GROUP);
    if (!optedOut.getActive()
        || !optedOut.getActual()
        || optedOut.getType() != Group.GroupType.PERSON) {
      throw unavailable();
    }
    Set<String> denied =
        optedOut.getMember().stream()
            .filter(member -> !member.getInactive() && current(member.getPeriod(), now))
            .map(ProviderAttribution::patientReference)
            .collect(Collectors.toUnmodifiableSet());
    Group result = source.copy();
    result.setText(null);
    result.getContained().clear();
    result
        .getMember()
        .removeIf(
            member ->
                member.getInactive()
                    || !current(member.getPeriod(), now)
                    || !attributedTo(member, organization));
    int count = result.getMember().size();
    result.getMember().removeIf(member -> denied.contains(patientReference(member)));
    result.setQuantity(result.getMember().size());
    if (count > result.getMember().size()) {
      result.getExtension().removeIf(extension -> OPT_OUT_COUNT.equals(extension.getUrl()));
      result.addExtension(
          OPT_OUT_COUNT, new Quantity().setValue(count - result.getMember().size()));
    }
    return result;
  }

  static Set<String> members(Group group) {
    return group.getMember().stream()
        .map(ProviderAttribution::patientReference)
        .collect(Collectors.toUnmodifiableSet());
  }

  private Group readGroup(String id) {
    try {
      return store.read(Group.class, id);
    } catch (BaseServerResponseException e) {
      throw unavailable();
    }
  }

  private boolean inNetwork(String organization, String payer, Date now) {
    Bundle affiliations;
    try {
      affiliations =
          store
              .search()
              .byUrl(
                  "OrganizationAffiliation?active=true&participating-organization=" + organization)
              .returnBundle(Bundle.class)
              .execute();
    } catch (BaseServerResponseException e) {
      throw unavailable();
    }
    return affiliations.getEntry().stream()
        .map(Bundle.BundleEntryComponent::getResource)
        .filter(OrganizationAffiliation.class::isInstance)
        .map(OrganizationAffiliation.class::cast)
        .anyMatch(
            affiliation ->
                affiliation.getActive()
                    && payer != null
                    && payer.equals(affiliation.getOrganization().getReference())
                    && organization.equals(
                        affiliation.getParticipatingOrganization().getReference())
                    && affiliation.hasNetwork()
                    && current(affiliation.getPeriod(), now));
  }

  private ProviderAccessProperties.Registration registration(String clientId) {
    var registration = clientId == null ? null : properties.clients().get(clientId);
    if (registration == null) {
      throw forbidden();
    }
    return registration;
  }

  private static boolean usable(Group group, Date now) {
    var contract = group.getExtensionByUrl(ATR_CONTRACT);
    if (contract != null
        && (!(contract.getValue() instanceof Period period) || !current(period, now))) {
      return false;
    }
    var status = group.getExtensionByUrl(ATR_STATUS);
    return group.getActive()
        && group.getActual()
        && group.getType() == Group.GroupType.PERSON
        && group.getMeta().getProfile().stream()
            .anyMatch(profile -> PROFILE.equals(profile.getValue()))
        && status != null
        && status.hasValue()
        && Set.of("open", "final").contains(status.getValue().primitiveValue());
  }

  private static boolean current(Period period, Date now) {
    return (!period.hasStart() || !period.getStart().after(now))
        && (!period.hasEnd() || !period.getEnd().before(now));
  }

  private static boolean attributedTo(Group.GroupMemberComponent member, String organization) {
    var attributedProvider = member.getExtensionByUrl(ATTRIBUTED_PROVIDER);
    return attributedProvider == null
        || attributedProvider.getValue() instanceof Reference reference
            && organization.equals(reference.getReference());
  }

  private static String patientReference(Group.GroupMemberComponent member) {
    String reference = member.getEntity().getReference();
    if (reference == null || !reference.matches("Patient/[A-Za-z0-9.-]{1,64}")) {
      throw unavailable();
    }
    return reference;
  }

  private static ForbiddenOperationException forbidden() {
    return new ForbiddenOperationException("Provider attribution is required");
  }

  private static UnclassifiedServerFailureException unavailable() {
    return new UnclassifiedServerFailureException(503, "Provider attribution is unavailable");
  }
}
