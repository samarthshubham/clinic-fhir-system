package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.service.PasSubscriptionNotifications.TOPIC;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.model.api.TemporalPrecisionEnum;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import io.github.samarthshubham.payer.config.PasSubscriptionProperties;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Pattern;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Claim;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.InstantType;
import org.hl7.fhir.r4.model.Meta;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Subscription;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class PasSubscriptionService {

  private static final Logger log = LoggerFactory.getLogger(PasSubscriptionService.class);

  static final String FILTER_CRITERIA =
      "http://hl7.org/fhir/uv/subscriptions-backport/StructureDefinition/backport-filter-criteria";
  static final String PAYLOAD_CONTENT =
      "http://hl7.org/fhir/uv/subscriptions-backport/StructureDefinition/backport-payload-content";
  static final String FILTER_PREFIX = "org-identifier=";
  static final int MAX_PER_CLIENT = 20;
  static final int MAX_HEADERS = 5;

  private static final Pattern HEADER = Pattern.compile("[A-Za-z0-9-]{1,64}:[ -~]{1,2000}");
  private static final Set<String> RESERVED_HEADERS =
      Set.of(
          "host",
          "content-length",
          "content-type",
          "connection",
          "transfer-encoding",
          "expect",
          "upgrade");

  private final PasSubscriptionStore store;
  private final PasSubscriptionDelivery delivery;
  private final PasSubscriptionProperties properties;
  private final FhirContext fhirContext;
  private final Clock clock;

  public PasSubscriptionService(
      PasSubscriptionStore store,
      PasSubscriptionDelivery delivery,
      PasSubscriptionProperties properties,
      FhirContext fhirContext,
      Clock clock) {
    this.store = store;
    this.delivery = delivery;
    this.properties = properties;
    this.fhirContext = fhirContext;
    this.clock = clock;
  }

  public synchronized Subscription create(String clientId, Subscription requested) {
    PasSubscriptionProperties.Registration registration = registration(clientId);
    validate(requested, registration);
    if (store.all().stream().filter(stored -> clientId.equals(stored.owner())).count()
        >= MAX_PER_CLIENT) {
      throw new UnprocessableEntityException(
          "A client can hold at most " + MAX_PER_CLIENT + " PAS subscriptions");
    }
    PasSubscriptionStore.Stored stored =
        store.create(clientId, accepted(requested, Subscription.SubscriptionStatus.REQUESTED));
    shakeHands(stored);
    return stored.subscription();
  }

  public Subscription read(String clientId, String id) {
    return owned(clientId, id).subscription();
  }

  public synchronized Subscription update(String clientId, String id, Subscription requested) {
    PasSubscriptionStore.Stored existing = owned(clientId, id);
    validate(requested, registration(clientId));
    boolean disabled = requested.getStatus() == Subscription.SubscriptionStatus.OFF;
    Subscription replacement =
        accepted(
            requested,
            disabled
                ? Subscription.SubscriptionStatus.OFF
                : Subscription.SubscriptionStatus.REQUESTED);
    replacement.setId(id);
    PasSubscriptionStore.Stored stored = existing.withSubscription(replacement);
    store.save(stored);
    if (!disabled) {
      shakeHands(stored);
    }
    return replacement;
  }

  public synchronized void delete(String clientId, String id) {
    owned(clientId, id);
    store.delete(id);
  }

  public void keepResponseContext(String claimId, Bundle response) {
    if (properties.clients().isEmpty() || store.findResponseContext(claimId).isPresent()) {
      return;
    }
    store.saveResponseContext(claimId, response);
  }

  public synchronized void decisionMade(Claim claim, ClaimResponse decision) {
    if (properties.clients().isEmpty()) {
      return;
    }
    String submitter = submitter(claim);
    Identifier provider = claim.getProvider().getIdentifier();
    List<PasSubscriptionStore.Stored> recipients =
        store.all().stream()
            .filter(stored -> stored.owner().equals(submitter))
            .filter(
                stored ->
                    stored.subscription().getStatus() == Subscription.SubscriptionStatus.ACTIVE)
            .filter(stored -> !ended(stored.subscription()))
            .filter(stored -> filtersOn(stored.subscription(), provider))
            .toList();
    if (recipients.isEmpty()) {
      return;
    }
    Optional<Bundle> context = store.findResponseContext(claim.getIdPart());
    if (context.isEmpty()) {
      log.warn("No PAS response context kept for Claim/{}", claim.getIdPart());
      return;
    }
    for (PasSubscriptionStore.Stored recipient : recipients) {
      PasSubscriptionStore.Stored counted = recipient.withEvents(recipient.events() + 1);
      store.save(counted);
      Bundle notification =
          PasSubscriptionNotifications.event(
              counted.id(),
              counted.events(),
              updatedResponse(context.get(), decision),
              clock.instant());
      send(counted, notification, () -> {}, () -> {});
    }
  }

  private void shakeHands(PasSubscriptionStore.Stored stored) {
    Bundle handshake = PasSubscriptionNotifications.handshake(stored.id(), clock.instant());
    send(
        stored,
        handshake,
        () -> setStatus(stored.id(), Subscription.SubscriptionStatus.ACTIVE, null),
        () ->
            setStatus(
                stored.id(),
                Subscription.SubscriptionStatus.ERROR,
                "The notification endpoint did not accept the handshake"));
  }

  private void send(
      PasSubscriptionStore.Stored stored,
      Bundle notification,
      Runnable delivered,
      Runnable gaveUp) {
    Subscription subscription = stored.subscription();
    URI endpoint = URI.create(subscription.getChannel().getEndpoint());
    if (properties.registration(stored.owner()).filter(it -> it.allows(endpoint)).isEmpty()) {
      log.warn("PAS subscription {} no longer has an allowed endpoint", stored.id());
      gaveUp.run();
      return;
    }
    delivery.deliver(
        endpoint,
        subscription.getChannel().getHeader().stream().map(StringType::getValue).toList(),
        subscription.getChannel().getPayload(),
        fhirContext.newJsonParser().encodeResourceToString(notification),
        delivered,
        gaveUp);
  }

  private synchronized void setStatus(
      String id, Subscription.SubscriptionStatus status, String error) {
    store
        .find(id)
        .filter(stored -> stored.subscription().getStatus() != Subscription.SubscriptionStatus.OFF)
        .ifPresent(
            stored -> {
              Subscription changed = stored.subscription().copy();
              changed.setStatus(status);
              changed.setError(error);
              store.save(stored.withSubscription(changed));
            });
  }

  private Bundle updatedResponse(Bundle context, ClaimResponse decision) {
    Bundle response = context.copy();
    ClaimResponse kept = (ClaimResponse) response.getEntryFirstRep().getResource();
    ClaimResponse wire = decision.copy();
    wire.setMeta(new Meta().setProfile(kept.getMeta().getProfile()));
    wire.setId(kept.getIdPart());
    wire.setPatient(kept.getPatient());
    wire.setInsurer(kept.getInsurer());
    wire.setRequestor(kept.getRequestor());
    wire.setRequest(kept.getRequest());
    response.getEntryFirstRep().setResource(wire);
    response.setTimestampElement(
        new InstantType(
            wire.getCreated(), TemporalPrecisionEnum.SECOND, TimeZone.getTimeZone("UTC")));
    return response;
  }

  private PasSubscriptionStore.Stored owned(String clientId, String id) {
    registration(clientId);
    return store
        .find(id)
        .filter(stored -> stored.owner().equals(clientId))
        .orElseThrow(() -> new ResourceNotFoundException(new IdType("Subscription", id)));
  }

  private PasSubscriptionProperties.Registration registration(String clientId) {
    return properties
        .registration(clientId)
        .orElseThrow(
            () ->
                new ForbiddenOperationException(
                    "This client is not registered to manage PAS subscriptions"));
  }

  private boolean ended(Subscription subscription) {
    return subscription.hasEnd() && !subscription.getEnd().toInstant().isAfter(clock.instant());
  }

  private static String submitter(Claim claim) {
    return claim.getMeta().getTag().stream()
        .filter(tag -> CdexRequestService.SUBMITTER_SYSTEM.equals(tag.getSystem()))
        .map(tag -> tag.getCode())
        .findFirst()
        .orElse("");
  }

  private static boolean filtersOn(Subscription subscription, Identifier organization) {
    return organization.hasValue()
        && subscription.getCriteriaElement().getExtensionsByUrl(FILTER_CRITERIA).stream()
            .map(Extension::getValue)
            .filter(StringType.class::isInstance)
            .map(value -> ((StringType) value).getValue())
            .anyMatch(
                value ->
                    value.equals(
                        FILTER_PREFIX + organization.getSystem() + "|" + organization.getValue()));
  }

  private static Subscription accepted(
      Subscription requested, Subscription.SubscriptionStatus status) {
    Subscription accepted = requested.copy();
    accepted.setId((String) null);
    accepted.setMeta(new Meta().setProfile(requested.getMeta().getProfile()));
    accepted.setStatus(status);
    accepted.setError(null);
    return accepted;
  }

  private void validate(
      Subscription subscription, PasSubscriptionProperties.Registration registration) {
    if (!TOPIC.equals(subscription.getCriteria())) {
      throw new UnprocessableEntityException(
          "Subscription.criteria must be the PAS subscription topic " + TOPIC);
    }
    List<Extension> filters = subscription.getCriteriaElement().getExtensionsByUrl(FILTER_CRITERIA);
    if (filters.size() != 1
        || !(filters.getFirst().getValue() instanceof StringType filter)
        || !filter.getValue().startsWith(FILTER_PREFIX)) {
      throw new UnprocessableEntityException(
          "Subscription.criteria needs one backport-filter-criteria extension: "
              + FILTER_PREFIX
              + "<system>|<value>");
    }
    if (!filter.getValue().equals(FILTER_PREFIX + registration.filterValue())) {
      throw new ForbiddenOperationException(
          "A client can only subscribe to its own organization's prior authorizations");
    }
    Subscription.SubscriptionChannelComponent channel = subscription.getChannel();
    if (channel.getType() != Subscription.SubscriptionChannelType.RESTHOOK) {
      throw new UnprocessableEntityException("Only the rest-hook channel type is supported");
    }
    if (!Set.of("application/fhir+json", "application/json").contains(channel.getPayload())) {
      throw new UnprocessableEntityException(
          "Subscription.channel.payload must be application/fhir+json");
    }
    Extension content = channel.getPayloadElement().getExtensionByUrl(PAYLOAD_CONTENT);
    if (content == null
        || !(content.getValue() instanceof CodeType code)
        || !"full-resource".equals(code.getValue())) {
      throw new UnprocessableEntityException(
          "Only the full-resource notification content is supported");
    }
    if (!registration.allows(endpoint(channel.getEndpoint()))) {
      throw new UnprocessableEntityException(
          "Subscription.channel.endpoint is not an allowed notification endpoint for this client");
    }
    requireHeaders(channel.getHeader());
  }

  private static URI endpoint(String value) {
    try {
      return value == null ? null : URI.create(value);
    } catch (IllegalArgumentException e) {
      throw new UnprocessableEntityException("Subscription.channel.endpoint is not a valid URL");
    }
  }

  private static void requireHeaders(List<StringType> headers) {
    boolean invalid =
        headers.size() > MAX_HEADERS
            || headers.stream()
                .map(StringType::getValue)
                .anyMatch(
                    header ->
                        header == null
                            || !HEADER.matcher(header).matches()
                            || RESERVED_HEADERS.contains(
                                header.substring(0, header.indexOf(':')).toLowerCase(Locale.ROOT)));
    if (invalid) {
      throw new UnprocessableEntityException(
          "Subscription.channel.header allows at most "
              + MAX_HEADERS
              + " plain request headers, and not Host, Content-Type or hop-by-hop headers");
    }
  }
}
