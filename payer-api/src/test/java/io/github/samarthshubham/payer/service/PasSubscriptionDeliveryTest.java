package io.github.samarthshubham.payer.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import io.github.samarthshubham.payer.config.PasSubscriptionProperties;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PasSubscriptionDeliveryTest {

  private record Received(String method, String contentType, String authorization, String body) {}

  private final List<Received> received = new CopyOnWriteArrayList<>();
  private final AtomicInteger failuresLeft = new AtomicInteger();
  private final AtomicInteger redirectedHits = new AtomicInteger();
  private HttpServer server;
  private PasSubscriptionDelivery delivery;

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/notify",
        exchange -> {
          received.add(
              new Received(
                  exchange.getRequestMethod(),
                  exchange.getRequestHeaders().getFirst("Content-Type"),
                  exchange.getRequestHeaders().getFirst("Authorization"),
                  new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
          exchange.sendResponseHeaders(failuresLeft.getAndDecrement() > 0 ? 503 : 200, -1);
          exchange.close();
        });
    server.createContext(
        "/redirect",
        exchange -> {
          exchange
              .getResponseHeaders()
              .add("Location", "http://127.0.0.1:" + server.getAddress().getPort() + "/target");
          exchange.sendResponseHeaders(302, -1);
          exchange.close();
        });
    server.createContext(
        "/target",
        exchange -> {
          redirectedHits.incrementAndGet();
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    server.start();
    delivery =
        new PasSubscriptionDelivery(
            new PasSubscriptionProperties(
                Map.of(), List.of(Duration.ZERO, Duration.ofMillis(20), Duration.ofMillis(20))));
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  @Test
  void postsTheNotificationWithItsHeadersAndReportsDelivery() {
    AtomicBoolean delivered = new AtomicBoolean();

    delivery.deliver(
        url("/notify"),
        List.of("Authorization: Bearer abc"),
        "application/fhir+json",
        "{\"resourceType\":\"Bundle\"}",
        () -> delivered.set(true),
        () -> {});

    await().untilTrue(delivered);
    assertThat(received)
        .containsExactly(
            new Received(
                "POST", "application/fhir+json", "Bearer abc", "{\"resourceType\":\"Bundle\"}"));
  }

  @Test
  void retriesAfterAFailureAndStillDelivers() {
    failuresLeft.set(2);
    AtomicBoolean delivered = new AtomicBoolean();

    delivery.deliver(
        url("/notify"),
        List.of(),
        "application/fhir+json",
        "{}",
        () -> delivered.set(true),
        () -> {});

    await().untilTrue(delivered);
    assertThat(received).hasSize(3);
  }

  @Test
  void givesUpAfterTheLastDelay() {
    failuresLeft.set(10);
    AtomicBoolean abandoned = new AtomicBoolean();

    delivery.deliver(
        url("/notify"),
        List.of(),
        "application/fhir+json",
        "{}",
        () -> {},
        () -> abandoned.set(true));

    await().untilTrue(abandoned);
    assertThat(received).hasSize(3);
  }

  @Test
  void treatsAnUnreachableEndpointAsAFailureAndNeverFollowsRedirects() {
    AtomicBoolean abandoned = new AtomicBoolean();
    delivery.deliver(
        URI.create("http://127.0.0.1:1/notify"),
        List.of(),
        "application/fhir+json",
        "{}",
        () -> {},
        () -> abandoned.set(true));
    await().untilTrue(abandoned);

    AtomicBoolean redirectAbandoned = new AtomicBoolean();
    delivery.deliver(
        url("/redirect"),
        List.of(),
        "application/fhir+json",
        "{}",
        () -> {},
        () -> redirectAbandoned.set(true));
    await().untilTrue(redirectAbandoned);
    assertThat(redirectedHits).hasValue(0);
  }

  private URI url(String path) {
    return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
  }
}
