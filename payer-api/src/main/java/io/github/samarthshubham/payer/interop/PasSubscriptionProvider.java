package io.github.samarthshubham.payer.interop;

import ca.uhn.fhir.rest.annotation.Create;
import ca.uhn.fhir.rest.annotation.Delete;
import ca.uhn.fhir.rest.annotation.IdParam;
import ca.uhn.fhir.rest.annotation.Read;
import ca.uhn.fhir.rest.annotation.ResourceParam;
import ca.uhn.fhir.rest.annotation.Update;
import ca.uhn.fhir.rest.api.MethodOutcome;
import ca.uhn.fhir.rest.server.IResourceProvider;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import io.github.samarthshubham.payer.service.PasSubscriptionService;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Subscription;
import org.springframework.stereotype.Component;

@Component
public class PasSubscriptionProvider implements IResourceProvider {

  private final PasSubscriptionService subscriptions;

  public PasSubscriptionProvider(PasSubscriptionService subscriptions) {
    this.subscriptions = subscriptions;
  }

  @Override
  public Class<? extends IBaseResource> getResourceType() {
    return Subscription.class;
  }

  @Create
  public MethodOutcome create(@ResourceParam Subscription subscription) {
    Subscription created = subscriptions.create(clientId(), subscription);
    return new MethodOutcome(created.getIdElement().toUnqualifiedVersionless(), true)
        .setResource(created);
  }

  @Read
  public Subscription read(@IdParam IdType id) {
    return subscriptions.read(clientId(), id.getIdPart());
  }

  @Update
  public MethodOutcome update(@IdParam IdType id, @ResourceParam Subscription subscription) {
    Subscription updated = subscriptions.update(clientId(), id.getIdPart(), subscription);
    return new MethodOutcome(updated.getIdElement().toUnqualifiedVersionless(), false)
        .setResource(updated);
  }

  @Delete
  public MethodOutcome delete(@IdParam IdType id) {
    subscriptions.delete(clientId(), id.getIdPart());
    return new MethodOutcome();
  }

  private static String clientId() {
    String clientId = ClaimSubmitProvider.clientId();
    if (clientId == null) {
      throw new ForbiddenOperationException("A system token is required to manage subscriptions");
    }
    return clientId;
  }
}
