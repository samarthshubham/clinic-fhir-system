package io.github.samarthshubham.payer.service;

public sealed interface ClientAuthentication {

  String JWT_BEARER_ASSERTION = "urn:ietf:params:oauth:client-assertion-type:jwt-bearer";

  record Secret(String clientId, String secret) implements ClientAuthentication {}

  record Assertion(String clientId, String assertion, String tokenUrl)
      implements ClientAuthentication {}
}
