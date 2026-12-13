package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.TokenClientParam;
import ca.uhn.fhir.rest.server.exceptions.ResourceGoneException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.samarthshubham.payer.mapper.PageMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.hl7.fhir.r4.model.Binary;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Subscription;
import org.springframework.stereotype.Component;

@Component
public class HapiPasSubscriptionStore implements PasSubscriptionStore {

  static final String SUBSCRIPTION_TAG =
      QuestionnairePackageService.PAYER_BASE + "/CodeSystem/pas-subscription";

  // The HAPI client sends a Binary as a raw body, so a JSON content type makes the server parse it
  // as a FHIR resource.
  private static final String OPAQUE_CONTENT_TYPE = "application/octet-stream";

  private record Envelope(String owner, long events, String subscription) {}

  private final IGenericClient fhirClient;
  private final FhirContext fhirContext;
  private final ObjectMapper mapper;

  public HapiPasSubscriptionStore(
      IGenericClient fhirClient, FhirContext fhirContext, ObjectMapper mapper) {
    this.fhirClient = fhirClient;
    this.fhirContext = fhirContext;
    this.mapper = mapper;
  }

  @Override
  public Stored create(String owner, Subscription subscription) {
    Binary binary = subscriptionBinary(new Stored(null, owner, 0, subscription));
    String id = writeTagged(binary, Bundle.HTTPVerb.POST, "Binary");
    subscription.setId(id);
    return new Stored(id, owner, 0, subscription);
  }

  @Override
  public Optional<Stored> find(String id) {
    try {
      return Optional.of(fhirClient.read().resource(Binary.class).withId(id).execute())
          .filter(binary -> binary.getMeta().getTag(SUBSCRIPTION_TAG, "registered") != null)
          .map(this::stored);
    } catch (ResourceNotFoundException e) {
      return Optional.empty();
    }
  }

  @Override
  public void save(Stored stored) {
    Binary binary = subscriptionBinary(stored);
    binary.setId(stored.id());
    writeTagged(binary, Bundle.HTTPVerb.PUT, "Binary/" + stored.id());
  }

  @Override
  public void delete(String id) {
    fhirClient.delete().resourceById("Binary", id).execute();
  }

  @Override
  public List<Stored> all() {
    Bundle page = taggedBinaries(SUBSCRIPTION_TAG, "registered");
    List<Stored> found = new ArrayList<>();
    while (true) {
      PageMapper.resources(page, Binary.class).stream().map(this::stored).forEach(found::add);
      if (page.getLink(Bundle.LINK_NEXT) == null) {
        return found;
      }
      page = fhirClient.loadPage().next(page).execute();
    }
  }

  @Override
  public Optional<Bundle> findResponseContext(String claimId) {
    try {
      Binary binary =
          fhirClient.read().resource(Binary.class).withId(responseContextId(claimId)).execute();
      return Optional.of(fhirContext.newJsonParser().parseResource(Bundle.class, text(binary)));
    } catch (ResourceNotFoundException | ResourceGoneException e) {
      return Optional.empty();
    }
  }

  @Override
  public void saveResponseContext(String claimId, Bundle response) {
    Binary binary = binary(fhirContext.newJsonParser().encodeResourceToString(response));
    binary.setId(responseContextId(claimId));
    fhirClient.update().resource(binary).execute();
  }

  private static String responseContextId(String claimId) {
    return "pas-context-" + claimId;
  }

  // The HAPI client sends a Binary on its own as a raw body, which drops meta.tag; inside a
  // transaction it is sent as a FHIR resource and keeps the tag that all() searches on.
  private String writeTagged(Binary binary, Bundle.HTTPVerb method, String url) {
    Bundle transaction = new Bundle().setType(Bundle.BundleType.TRANSACTION);
    transaction.addEntry().setResource(binary).getRequest().setMethod(method).setUrl(url);
    Bundle response = fhirClient.transaction().withBundle(transaction).execute();
    return new IdType(response.getEntryFirstRep().getResponse().getLocation()).getIdPart();
  }

  private Bundle taggedBinaries(String system, String code) {
    return fhirClient
        .search()
        .forResource(Binary.class)
        .where(new TokenClientParam("_tag").exactly().systemAndCode(system, code))
        .returnBundle(Bundle.class)
        .execute();
  }

  private Binary subscriptionBinary(Stored stored) {
    try {
      Binary binary =
          binary(
              mapper.writeValueAsString(
                  new Envelope(
                      stored.owner(),
                      stored.events(),
                      fhirContext.newJsonParser().encodeResourceToString(stored.subscription()))));
      binary.getMeta().addTag(SUBSCRIPTION_TAG, "registered", null);
      return binary;
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Cannot store the subscription", e);
    }
  }

  private Stored stored(Binary binary) {
    try {
      Envelope envelope = mapper.readValue(text(binary), Envelope.class);
      Subscription subscription =
          fhirContext.newJsonParser().parseResource(Subscription.class, envelope.subscription());
      subscription.setId(binary.getIdElement().getIdPart());
      return new Stored(
          binary.getIdElement().getIdPart(), envelope.owner(), envelope.events(), subscription);
    } catch (IOException e) {
      throw new IllegalStateException("Stored PAS subscription is unreadable", e);
    }
  }

  private static Binary binary(String json) {
    Binary binary = new Binary();
    binary.setContentType(OPAQUE_CONTENT_TYPE);
    binary.setData(json.getBytes(StandardCharsets.UTF_8));
    return binary;
  }

  private static String text(Binary binary) {
    return new String(binary.getData(), StandardCharsets.UTF_8);
  }
}
