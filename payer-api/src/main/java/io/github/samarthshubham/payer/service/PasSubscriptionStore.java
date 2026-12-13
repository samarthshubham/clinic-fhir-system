package io.github.samarthshubham.payer.service;

import java.util.List;
import java.util.Optional;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Subscription;

public interface PasSubscriptionStore {

  record Stored(String id, String owner, long events, Subscription subscription) {

    Stored withSubscription(Subscription changed) {
      return new Stored(id, owner, events, changed);
    }

    Stored withEvents(long count) {
      return new Stored(id, owner, count, subscription);
    }
  }

  Stored create(String owner, Subscription subscription);

  Optional<Stored> find(String id);

  void save(Stored stored);

  void delete(String id);

  List<Stored> all();

  Optional<Bundle> findResponseContext(String claimId);

  void saveResponseContext(String claimId, Bundle response);
}
