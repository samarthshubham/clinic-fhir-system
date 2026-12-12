package io.github.samarthshubham.payer.interop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.client.api.ServerValidationModeEnum;
import ca.uhn.fhir.rest.client.interceptor.BearerTokenAuthInterceptor;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import com.sun.net.httpserver.HttpServer;
import io.github.samarthshubham.payer.service.PasSubscriptionStore;
import io.github.samarthshubham.payer.service.TokenService;
import io.github.samarthshubham.payer.support.FhirClientStub;
import io.github.samarthshubham.payer.support.InMemoryPasSubscriptionStore;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Subscription;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PasSubscriptionInteropTest.InMemoryStore.class)
class PasSubscriptionInteropTest {

  private static final String NPI = "http://hl7.org/fhir/sid/us-npi";
  private static final String SCOPES = "system/Subscription.crud";
  private static final List<String> notifications = new CopyOnWriteArrayList<>();
  private static HttpServer receiver;

  @TestConfiguration
  static class InMemoryStore {
    @Bean
    @Primary
    PasSubscriptionStore inMemoryPasSubscriptionStore() {
      return new InMemoryPasSubscriptionStore();
    }
  }

  @TestBean private IGenericClient fhirClient;

  @LocalServerPort private int port;
  @Autowired private TokenService tokenService;

  static IGenericClient fhirClient() {
    return new FhirClientStub().client();
  }

  @BeforeAll
  static void startReceiver() throws IOException {
    receiver = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    receiver.createContext(
        "/notify",
        exchange -> {
          notifications.add(
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    receiver.start();
  }

  @AfterAll
  static void stopReceiver() {
    receiver.stop(0);
  }

  @DynamicPropertySource
  static void clients(DynamicPropertyRegistry registry) throws IOException {
    if (receiver == null) {
      startReceiver();
    }
    String prefix = "http://127.0.0.1:" + receiver.getAddress().getPort() + "/";
    for (String[] client :
        new String[][] {{"kestrel-pas-client", "1987654328"}, {"other-pas-client", "1306849450"}}) {
      String base = "payer.pas-subscriptions.clients." + client[0];
      registry.add(base + ".organization-identifier-system", () -> NPI);
      registry.add(base + ".organization-identifier", () -> client[1]);
      registry.add(base + ".endpoint-prefixes[0]", () -> prefix);
    }
    registry.add("payer.pas-subscriptions.delivery-delays", () -> "0ms");
  }

  @Test
  void aClientManagesItsOwnSubscriptionOverFhirRest() {
    IGenericClient kestrel = clientFor("kestrel-pas-client", SCOPES);

    Subscription created =
        (Subscription)
            kestrel.create().resource(subscription("1987654328")).execute().getResource();
    String id = created.getIdElement().getIdPart();

    assertThat(created.getStatus()).isEqualTo(Subscription.SubscriptionStatus.REQUESTED);
    await().until(() -> !notifications.isEmpty());
    await()
        .until(
            () ->
                kestrel.read().resource(Subscription.class).withId(id).execute().getStatus()
                    == Subscription.SubscriptionStatus.ACTIVE);

    Subscription off = subscription("1987654328");
    off.setStatus(Subscription.SubscriptionStatus.OFF);
    kestrel.update().resource(off).withId(id).execute();
    assertThat(kestrel.read().resource(Subscription.class).withId(id).execute().getStatus())
        .isEqualTo(Subscription.SubscriptionStatus.OFF);

    kestrel.delete().resourceById("Subscription", id).execute();
    assertThatThrownBy(() -> kestrel.read().resource(Subscription.class).withId(id).execute())
        .isInstanceOf(ResourceNotFoundException.class);
  }

  @Test
  void anotherClientCannotSeeChangeOrSubscribeToSomeoneElsesOrganization() {
    IGenericClient kestrel = clientFor("kestrel-pas-client", SCOPES);
    IGenericClient other = clientFor("other-pas-client", SCOPES);
    String id = kestrel.create().resource(subscription("1987654328")).execute().getId().getIdPart();

    assertThatThrownBy(() -> other.read().resource(Subscription.class).withId(id).execute())
        .isInstanceOf(ResourceNotFoundException.class);
    assertThatThrownBy(() -> other.delete().resourceById("Subscription", id).execute())
        .isInstanceOf(ResourceNotFoundException.class);
    assertThatThrownBy(() -> other.create().resource(subscription("1987654328")).execute())
        .isInstanceOf(ForbiddenOperationException.class);
    assertThat(kestrel.read().resource(Subscription.class).withId(id).execute()).isNotNull();
  }

  @Test
  void rejectsAnEndpointOutsideTheClientsAllowList() {
    IGenericClient kestrel = clientFor("kestrel-pas-client", SCOPES);
    Subscription ssrf = subscription("1987654328");
    ssrf.getChannel().setEndpoint("http://169.254.169.254/latest/meta-data");

    assertThatThrownBy(() -> kestrel.create().resource(ssrf).execute())
        .isInstanceOf(UnprocessableEntityException.class);
  }

  @Test
  void aClientWithoutTheSubscriptionScopeOrRegistrationIsRefused() {
    IGenericClient noScope = clientFor("kestrel-pas-client", "system/Claim.c system/Claim.r");
    IGenericClient unregistered = clientFor("clinic-api", SCOPES);

    assertThatThrownBy(() -> noScope.create().resource(subscription("1987654328")).execute())
        .isInstanceOf(ForbiddenOperationException.class);
    assertThatThrownBy(() -> unregistered.create().resource(subscription("1987654328")).execute())
        .isInstanceOf(ForbiddenOperationException.class);
  }

  private IGenericClient clientFor(String clientId, String scopes) {
    FhirContext fhirContext = FhirContext.forR4Cached();
    fhirContext.getRestfulClientFactory().setServerValidationMode(ServerValidationModeEnum.NEVER);
    IGenericClient client =
        fhirContext.newRestfulGenericClient("http://localhost:" + port + "/fhir");
    client.registerInterceptor(
        new BearerTokenAuthInterceptor(
            tokenService.issueSystemToken(clientId, List.of(scopes.split(" "))).accessToken()));
    return client;
  }

  private static Subscription subscription(String npi) {
    Subscription subscription = new Subscription();
    subscription.setStatus(Subscription.SubscriptionStatus.REQUESTED);
    subscription.setReason("Prior authorization decisions");
    subscription.setCriteria(
        "http://hl7.org/fhir/us/davinci-pas/SubscriptionTopic/PASSubscriptionTopic");
    subscription
        .getCriteriaElement()
        .addExtension(
            new Extension(
                "http://hl7.org/fhir/uv/subscriptions-backport/StructureDefinition/backport-filter-criteria",
                new StringType("org-identifier=" + NPI + "|" + npi)));
    subscription
        .getChannel()
        .setType(Subscription.SubscriptionChannelType.RESTHOOK)
        .setEndpoint("http://127.0.0.1:" + receiver.getAddress().getPort() + "/notify")
        .setPayload("application/fhir+json")
        .getPayloadElement()
        .addExtension(
            new Extension(
                "http://hl7.org/fhir/uv/subscriptions-backport/StructureDefinition/backport-payload-content",
                new CodeType("full-resource")));
    return subscription;
  }
}
