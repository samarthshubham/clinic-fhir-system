package io.github.samarthshubham.payer.support;

import io.github.samarthshubham.payer.service.PasSubscriptionStore;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Subscription;

public class InMemoryPasSubscriptionStore implements PasSubscriptionStore {

  private final Map<String, Stored> subscriptions = new LinkedHashMap<>();
  private final Map<String, Bundle> contexts = new LinkedHashMap<>();
  private final AtomicInteger ids = new AtomicInteger(1);

  @Override
  public Stored create(String owner, Subscription subscription) {
    String id = "sub-" + ids.getAndIncrement();
    subscription.setId(id);
    Stored stored = new Stored(id, owner, 0, subscription);
    subscriptions.put(id, stored);
    return stored;
  }

  @Override
  public Optional<Stored> find(String id) {
    return Optional.ofNullable(subscriptions.get(id));
  }

  @Override
  public void save(Stored stored) {
    subscriptions.put(stored.id(), stored);
  }

  @Override
  public void delete(String id) {
    subscriptions.remove(id);
  }

  @Override
  public List<Stored> all() {
    return List.copyOf(subscriptions.values());
  }

  @Override
  public Optional<Bundle> findResponseContext(String claimId) {
    return Optional.ofNullable(contexts.get(claimId)).map(Bundle::copy);
  }

  @Override
  public void saveResponseContext(String claimId, Bundle response) {
    contexts.put(claimId, response.copy());
  }
}
