package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.support.GoldenFhir.fixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import io.github.samarthshubham.payer.config.PasSubscriptionProperties;
import io.github.samarthshubham.payer.support.InMemoryPasSubscriptionStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Claim;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Subscription;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PasSubscriptionServiceTest {

  private static final FhirContext FHIR = FhirContext.forR4Cached();
  private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
  private static final String NPI = "http://hl7.org/fhir/sid/us-npi";
  private static final String ENDPOINT = "http://localhost:4567/custom/pas/notify";
  private static final String FILTER = "org-identifier=" + NPI + "|1987654328";

  private record Posted(URI endpoint, List<String> headers, String contentType, String body) {}

  private final List<Posted> posted = new ArrayList<>();
  private final List<Boolean> acceptance = new ArrayList<>();
  private final InMemoryPasSubscriptionStore store = new InMemoryPasSubscriptionStore();
  private PasSubscriptionService service;

  @BeforeEach
  void setUp() {
    PasSubscriptionProperties.Registration registration =
        new PasSubscriptionProperties.Registration(
            NPI, "1987654328", List.of("http://localhost:4567/"));
    PasSubscriptionProperties properties =
        new PasSubscriptionProperties(
            Map.of(
                "kestrel-pas-client",
                registration,
                "other-client",
                new PasSubscriptionProperties.Registration(
                    NPI, "1306849450", List.of("http://localhost:4567/"))),
            List.of(Duration.ZERO, Duration.ZERO));
    PasSubscriptionDelivery delivery =
        new PasSubscriptionDelivery(
            (endpoint, headers, contentType, body) -> {
              posted.add(new Posted(endpoint, headers, contentType, body));
              return acceptance.isEmpty() || acceptance.removeFirst();
            },
            Runnable::run,
            properties.deliveryDelays());
    service =
        new PasSubscriptionService(
            store, delivery, properties, FHIR, Clock.fixed(NOW, ZoneOffset.UTC));
  }

  @Test
  void createdSubscriptionBecomesActiveWhenTheHandshakeIsAccepted() {
    Subscription created = service.create("kestrel-pas-client", subscription());

    assertThat(created.getIdPart()).isNotBlank();
    assertThat(store.find(created.getIdPart()).orElseThrow().subscription().getStatus())
        .isEqualTo(Subscription.SubscriptionStatus.ACTIVE);
    assertThat(posted).hasSize(1);
    Bundle handshake = FHIR.newJsonParser().parseResource(Bundle.class, posted.getFirst().body());
    write("pas/notification-handshake.json", posted.getFirst().body());
    assertThat(handshake.getType()).isEqualTo(Bundle.BundleType.HISTORY);
    Parameters status = (Parameters) handshake.getEntryFirstRep().getResource();
    assertThat(status.getParameterValue("type").primitiveValue()).isEqualTo("handshake");
    assertThat(status.getParameterValue("status").primitiveValue()).isEqualTo("requested");
    assertThat(posted.getFirst().contentType()).isEqualTo("application/fhir+json");
    assertThat(posted.getFirst().headers()).containsExactly("Authorization: Bearer abc");
  }

  @Test
  void subscriptionGoesToErrorWhenEveryHandshakeAttemptFails() {
    acceptance.addAll(List.of(false, false));

    Subscription created = service.create("kestrel-pas-client", subscription());

    Subscription stored = store.find(created.getIdPart()).orElseThrow().subscription();
    assertThat(stored.getStatus()).isEqualTo(Subscription.SubscriptionStatus.ERROR);
    assertThat(stored.getError()).contains("handshake");
    assertThat(posted).hasSize(2);
  }

  @Test
  void unregisteredClientsCannotManageSubscriptions() {
    assertThatThrownBy(() -> service.create("clinic-api", subscription()))
        .isInstanceOf(ForbiddenOperationException.class);
    assertThatThrownBy(() -> service.read("clinic-api", "sub-1"))
        .isInstanceOf(ForbiddenOperationException.class);
  }

  @Test
  void aClientCannotReadChangeOrDeleteAnotherClientsSubscription() {
    String id = service.create("kestrel-pas-client", subscription()).getIdPart();

    assertThatThrownBy(() -> service.read("other-client", id))
        .isInstanceOf(ResourceNotFoundException.class);
    assertThatThrownBy(() -> service.update("other-client", id, subscription()))
        .isInstanceOf(ResourceNotFoundException.class);
    assertThatThrownBy(() -> service.delete("other-client", id))
        .isInstanceOf(ResourceNotFoundException.class);
    assertThat(store.find(id)).isPresent();
  }

  @Test
  void theFilterMustNameTheClientsOwnOrganization() {
    Subscription foreign = subscription();
    foreign
        .getCriteriaElement()
        .getExtensionsByUrl(PasSubscriptionService.FILTER_CRITERIA)
        .getFirst()
        .setValue(new StringType("org-identifier=" + NPI + "|1306849450"));

    assertThatThrownBy(() -> service.create("kestrel-pas-client", foreign))
        .isInstanceOf(ForbiddenOperationException.class);
    assertThat(store.all()).isEmpty();
  }

  @Test
  void rejectsSubscriptionsOutsideTheSupportedShape() {
    Subscription wrongTopic = subscription();
    wrongTopic.setCriteria("http://example.org/topic");
    Subscription noFilter = subscription();
    noFilter.getCriteriaElement().getExtension().clear();
    Subscription websocket = subscription();
    websocket.getChannel().setType(Subscription.SubscriptionChannelType.WEBSOCKET);
    Subscription xml = subscription();
    xml.getChannel().setPayload("application/fhir+xml");
    Subscription idOnly = subscription();
    idOnly
        .getChannel()
        .getPayloadElement()
        .getExtensionByUrl(PasSubscriptionService.PAYLOAD_CONTENT)
        .setValue(new CodeType("id-only"));
    Subscription noContent = subscription();
    noContent.getChannel().getPayloadElement().getExtension().clear();
    Subscription foreignEndpoint = subscription();
    foreignEndpoint.getChannel().setEndpoint("http://169.254.169.254/latest");
    Subscription badEndpoint = subscription();
    badEndpoint.getChannel().setEndpoint("http://localhost:4567/a b");
    Subscription noEndpoint = subscription();
    noEndpoint.getChannel().setEndpoint(null);

    for (Subscription invalid :
        List.of(
            wrongTopic,
            noFilter,
            websocket,
            xml,
            idOnly,
            noContent,
            foreignEndpoint,
            badEndpoint,
            noEndpoint)) {
      assertThatThrownBy(() -> service.create("kestrel-pas-client", invalid))
          .isInstanceOf(UnprocessableEntityException.class);
    }
    assertThat(store.all()).isEmpty();
    assertThat(posted).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Host: example.org",
        "Content-Type: text/plain",
        "Transfer-Encoding: chunked",
        "no colon",
        "X-Bad: line\r\nInjected: yes",
      })
  void rejectsReservedAndMalformedHeaders(String header) {
    Subscription invalid = subscription();
    invalid.getChannel().getHeader().clear();
    invalid.getChannel().addHeader(header);

    assertThatThrownBy(() -> service.create("kestrel-pas-client", invalid))
        .isInstanceOf(UnprocessableEntityException.class);
  }

  @Test
  void rejectsMoreThanFiveHeaders() {
    Subscription invalid = subscription();
    for (int i = 0; i < 5; i++) {
      invalid.getChannel().addHeader("X-Extra-" + i + ": v");
    }

    assertThatThrownBy(() -> service.create("kestrel-pas-client", invalid))
        .isInstanceOf(UnprocessableEntityException.class);
  }

  @Test
  void limitsHowManySubscriptionsOneClientHolds() {
    for (int i = 0; i < PasSubscriptionService.MAX_PER_CLIENT; i++) {
      service.create("kestrel-pas-client", subscription());
    }

    assertThatThrownBy(() -> service.create("kestrel-pas-client", subscription()))
        .isInstanceOf(UnprocessableEntityException.class)
        .hasMessageContaining("at most");
    assertThat(service.create("other-client", otherSubscription())).isNotNull();
  }

  @Test
  void updateRestartsTheHandshakeAndOffStopsNotifications() {
    String id = service.create("kestrel-pas-client", subscription()).getIdPart();
    posted.clear();

    Subscription changed = subscription();
    changed.getChannel().setEndpoint("http://localhost:4567/custom/pas/other");
    Subscription updated = service.update("kestrel-pas-client", id, changed);

    assertThat(updated.getIdPart()).isEqualTo(id);
    assertThat(store.find(id).orElseThrow().subscription().getStatus())
        .isEqualTo(Subscription.SubscriptionStatus.ACTIVE);
    assertThat(posted).hasSize(1);
    assertThat(posted.getFirst().endpoint().getPath()).isEqualTo("/custom/pas/other");

    posted.clear();
    Subscription off = subscription();
    off.setStatus(Subscription.SubscriptionStatus.OFF);
    service.update("kestrel-pas-client", id, off);
    assertThat(posted).isEmpty();
    assertThat(store.find(id).orElseThrow().subscription().getStatus())
        .isEqualTo(Subscription.SubscriptionStatus.OFF);
  }

  @Test
  void deleteRemovesTheSubscription() {
    String id = service.create("kestrel-pas-client", subscription()).getIdPart();

    service.delete("kestrel-pas-client", id);

    assertThatThrownBy(() -> service.read("kestrel-pas-client", id))
        .isInstanceOf(ResourceNotFoundException.class);
  }

  @Test
  void aDecisionNotifiesTheSubmittersActiveSubscriptionWithTheUpdatedResponse() {
    service.create("kestrel-pas-client", subscription());
    service.create("other-client", otherSubscription());
    keepPendedResponse("claim-1");
    posted.clear();

    service.decisionMade(claim("claim-1", "kestrel-pas-client", "1987654328"), decision());

    assertThat(posted).hasSize(1);
    Bundle notification =
        FHIR.newJsonParser().parseResource(Bundle.class, posted.getFirst().body());
    write("pas/notification-event.json", posted.getFirst().body());
    Parameters status = (Parameters) notification.getEntry().getFirst().getResource();
    assertThat(status.getParameterValue("type").primitiveValue()).isEqualTo("event-notification");
    assertThat(status.getParameterValue("status").primitiveValue()).isEqualTo("active");
    assertThat(store.all().getFirst().events()).isEqualTo(1);
    Bundle focus = (Bundle) notification.getEntry().get(1).getResource();
    ClaimResponse response = (ClaimResponse) focus.getEntryFirstRep().getResource();
    assertThat(response.getOutcome()).isEqualTo(ClaimResponse.RemittanceOutcome.COMPLETE);
    assertThat(response.getPreAuthRef()).isEqualTo("PHP-PA-DECIDED");
    assertThat(response.getInsurer().getReference())
        .isEqualTo("http://praxishealthplan.example/fhir/Organization/praxis-health-plan");
  }

  @Test
  void aDecisionDoesNotNotifyWhenNothingMatches() {
    keepPendedResponse("claim-1");
    keepPendedResponse("claim-2");
    String id = service.create("kestrel-pas-client", subscription()).getIdPart();
    Subscription ended = subscription();
    ended.setEnd(Date.from(NOW.minusSeconds(60)));
    String endedId = service.create("kestrel-pas-client", ended).getIdPart();
    posted.clear();

    service.decisionMade(claim("claim-1", "other-client", "1987654328"), decision());
    service.decisionMade(claim("claim-1", "kestrel-pas-client", "1306849450"), decision());
    service.decisionMade(claim("claim-9", "kestrel-pas-client", "1987654328"), decision());
    store.find(id).ifPresent(stored -> service.delete("kestrel-pas-client", id));
    service.decisionMade(claim("claim-2", "kestrel-pas-client", "1987654328"), decision());

    assertThat(posted).isEmpty();
    assertThat(store.find(endedId)).isPresent();
  }

  @Test
  void keepsTheResponseOnlyOnceAndOnlyWhenClientsAreRegistered() {
    service.keepResponseContext("claim-1", fixture(Bundle.class, "pas/response-pended.json"));
    Bundle second = fixture(Bundle.class, "pas/response-approved.json");
    service.keepResponseContext("claim-1", second);

    Bundle kept = store.findResponseContext("claim-1").orElseThrow();
    assertThat(kept.getEntryFirstRep().getResource().getIdElement().getIdPart()).isEqualTo("2");

    PasSubscriptionService withoutClients =
        new PasSubscriptionService(
            store,
            new PasSubscriptionDelivery(
                (e, h, c, b) -> true, Runnable::run, List.of(Duration.ZERO)),
            new PasSubscriptionProperties(Map.of(), null),
            FHIR,
            Clock.fixed(NOW, ZoneOffset.UTC));
    withoutClients.keepResponseContext("claim-7", second);
    withoutClients.decisionMade(claim("claim-7", "kestrel-pas-client", "1987654328"), decision());
    assertThat(store.findResponseContext("claim-7")).isEmpty();
    assertThat(posted).isEmpty();
  }

  private static void write(String name, String json) {
    try {
      Path path = Path.of("target", "fhir-out", name);
      Files.createDirectories(path.getParent());
      Files.writeString(path, json + "\n");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private void keepPendedResponse(String claimId) {
    service.keepResponseContext(claimId, fixture(Bundle.class, "pas/response-pended.json"));
  }

  private static Claim claim(String id, String submitter, String npi) {
    Claim claim = new Claim();
    claim.setId(id);
    claim.getMeta().addTag(CdexRequestService.SUBMITTER_SYSTEM, submitter, null);
    claim.getProvider().getIdentifier().setSystem(NPI).setValue(npi);
    return claim;
  }

  private static ClaimResponse decision() {
    ClaimResponse decision = new ClaimResponse();
    decision.setOutcome(ClaimResponse.RemittanceOutcome.COMPLETE);
    decision.setPreAuthRef("PHP-PA-DECIDED");
    decision
        .getType()
        .addCoding()
        .setSystem("http://terminology.hl7.org/CodeSystem/claim-type")
        .setCode("professional");
    decision.setCreated(Date.from(NOW));
    decision.setUse(ClaimResponse.Use.PREAUTHORIZATION);
    decision.setStatus(ClaimResponse.ClaimResponseStatus.ACTIVE);
    return decision;
  }

  private static Subscription subscription() {
    return subscriptionFor(FILTER);
  }

  private static Subscription otherSubscription() {
    return subscriptionFor("org-identifier=" + NPI + "|1306849450");
  }

  private static Subscription subscriptionFor(String filter) {
    Subscription subscription = new Subscription();
    subscription.setStatus(Subscription.SubscriptionStatus.REQUESTED);
    subscription.setReason("Prior authorization decisions");
    subscription.setCriteria(PasSubscriptionNotifications.TOPIC);
    subscription
        .getCriteriaElement()
        .addExtension(
            new Extension(PasSubscriptionService.FILTER_CRITERIA, new StringType(filter)));
    Subscription.SubscriptionChannelComponent channel = subscription.getChannel();
    channel.setType(Subscription.SubscriptionChannelType.RESTHOOK);
    channel.setEndpoint(ENDPOINT);
    channel.setPayload("application/fhir+json");
    channel
        .getPayloadElement()
        .addExtension(
            new Extension(PasSubscriptionService.PAYLOAD_CONTENT, new CodeType("full-resource")));
    channel.addHeader("Authorization: Bearer abc");
    return subscription;
  }
}
