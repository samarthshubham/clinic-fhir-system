package io.github.samarthshubham.payer.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ca.uhn.fhir.context.FhirContext;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import io.github.samarthshubham.payer.exception.CdexDeliveryException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.hl7.fhir.r4.model.Task;
import org.junit.jupiter.api.Test;

class CdexTaskDeliveryTest {

  @Test
  void sendsFhirWithAPurposeBoundSystemCredentialAndRejectsUnsuccessfulDelivery() throws Exception {
    AtomicReference<String> bearer = new AtomicReference<>();
    AtomicReference<String> body = new AtomicReference<>();
    AtomicInteger status = new AtomicInteger(201);
    var server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server.createContext(
        "/fhir/Task",
        exchange -> {
          try (exchange) {
            bearer.set(exchange.getRequestHeaders().getFirst("Authorization"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(status.get(), -1);
          }
        });
    server.start();
    try {
      String url = "http://localhost:" + server.getAddress().getPort() + "/";
      var fhir = FhirContext.forR4Cached();
      var delivery =
          new CdexTaskDelivery(
              fhir, Clock.systemUTC(), url, "cdex-test-key-of-at-least-thirty-two-bytes");
      delivery.send(new Task().setStatus(Task.TaskStatus.REQUESTED));
      assertThat(fhir.newJsonParser().parseResource(Task.class, body.get()).getStatus())
          .isEqualTo(Task.TaskStatus.REQUESTED);
      assertThat(bearer.get()).startsWith("Bearer ");
      var claims = SignedJWT.parse(bearer.get().substring("Bearer ".length())).getJWTClaimsSet();
      assertThat(claims.getAudience()).containsExactly("clinic-api");
      assertThat(claims.getStringClaim("scope")).isEqualTo("system/Task.c");

      status.set(503);
      assertThatThrownBy(() -> delivery.send(new Task())).isInstanceOf(CdexDeliveryException.class);
      status.set(302);
      assertThatThrownBy(() -> delivery.send(new Task())).isInstanceOf(CdexDeliveryException.class);
      assertThatThrownBy(
              () -> new CdexTaskDelivery(fhir, Clock.systemUTC(), url, "").send(new Task()))
          .isInstanceOf(CdexDeliveryException.class);
    } finally {
      server.stop(0);
    }
  }
}
