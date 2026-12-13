package io.github.samarthshubham.payer.service;

import io.github.samarthshubham.payer.config.PasSubscriptionProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class PasSubscriptionDelivery {

  private static final Logger log = LoggerFactory.getLogger(PasSubscriptionDelivery.class);

  public interface Sender {
    boolean post(URI endpoint, List<String> headers, String contentType, String body);
  }

  private final Sender sender;
  private final Executor executor;
  private final List<Duration> delays;

  @Autowired
  public PasSubscriptionDelivery(PasSubscriptionProperties properties) {
    this(
        new HttpSender(), Executors.newVirtualThreadPerTaskExecutor(), properties.deliveryDelays());
  }

  public PasSubscriptionDelivery(Sender sender, Executor executor, List<Duration> delays) {
    this.sender = sender;
    this.executor = executor;
    this.delays = delays;
  }

  /**
   * Posts the notification after the first delay and retries on later delays, off the request
   * thread. The first delay lets the response that created a Subscription reach its client before
   * the handshake arrives.
   */
  public void deliver(
      URI endpoint,
      List<String> headers,
      String contentType,
      String body,
      Runnable delivered,
      Runnable abandoned) {
    executor.execute(
        () -> {
          for (Duration delay : delays) {
            if (!pause(delay)) {
              return;
            }
            if (sender.post(endpoint, headers, contentType, body)) {
              delivered.run();
              return;
            }
          }
          abandoned.run();
        });
  }

  private static boolean pause(Duration delay) {
    try {
      Thread.sleep(delay);
      return true;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private static final class HttpSender implements Sender {

    private final HttpClient client =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @Override
    public boolean post(URI endpoint, List<String> headers, String contentType, String body) {
      try {
        HttpRequest.Builder request =
            HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofString(body));
        for (String header : headers) {
          int colon = header.indexOf(':');
          request.header(header.substring(0, colon).strip(), header.substring(colon + 1).strip());
        }
        int status =
            client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        return status >= 200 && status < 300;
      } catch (IOException | IllegalArgumentException e) {
        log.warn("PAS notification delivery failed: {}", e.getClass().getSimpleName());
        return false;
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return false;
      }
    }
  }
}
