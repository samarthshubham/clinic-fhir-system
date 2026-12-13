package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.service.HapiPasSubscriptionStore.SUBSCRIPTION_TAG;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.ICriterion;
import ca.uhn.fhir.rest.gclient.ITransactionTyped;
import ca.uhn.fhir.rest.gclient.IUpdateTyped;
import ca.uhn.fhir.rest.server.exceptions.ResourceGoneException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.hl7.fhir.r4.model.Binary;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Subscription;
import org.junit.jupiter.api.Test;

class HapiPasSubscriptionStoreTest {

  private static final FhirContext FHIR = FhirContext.forR4Cached();

  private final IGenericClient client = mock(IGenericClient.class, RETURNS_DEEP_STUBS);
  private final HapiPasSubscriptionStore store =
      new HapiPasSubscriptionStore(client, FHIR, new ObjectMapper());
  private final List<Binary> created = new ArrayList<>();
  private final List<Binary> updated = new ArrayList<>();
  private final List<Bundle.BundleEntryRequestComponent> transactionRequests = new ArrayList<>();
  private final IUpdateTyped updateTyped = mock(IUpdateTyped.class, RETURNS_DEEP_STUBS);

  @SuppressWarnings("unchecked")
  private void captureWrites(String assignedId) {
    ITransactionTyped<Bundle> transactionTyped = mock(ITransactionTyped.class);
    Bundle transactionResponse = new Bundle().setType(Bundle.BundleType.TRANSACTIONRESPONSE);
    transactionResponse.addEntry().getResponse().setStatus("201 Created").setLocation(assignedId);
    when(transactionTyped.execute()).thenReturn(transactionResponse);
    when(client.transaction().withBundle(any(Bundle.class)))
        .thenAnswer(
            call -> {
              Bundle.BundleEntryComponent entry = call.<Bundle>getArgument(0).getEntryFirstRep();
              transactionRequests.add(entry.getRequest());
              (entry.getRequest().getMethod() == Bundle.HTTPVerb.POST ? created : updated)
                  .add((Binary) entry.getResource());
              return transactionTyped;
            });
    when(client.update().resource(any(Binary.class)))
        .thenAnswer(
            call -> {
              updated.add(call.getArgument(0));
              return updateTyped;
            });
  }

  private void searchReturns(Bundle... pages) {
    when(client
            .search()
            .forResource(Binary.class)
            .where(any(ICriterion.class))
            .returnBundle(Bundle.class)
            .execute())
        .thenReturn(pages[0]);
    for (int i = 1; i < pages.length; i++) {
      when(client.loadPage().next(pages[i - 1]).execute()).thenReturn(pages[i]);
    }
  }

  @Test
  void createsATaggedBinaryHoldingTheOwnerAndTheSubscription() {
    captureWrites("Binary/42/_history/1");

    PasSubscriptionStore.Stored stored =
        store.create(
            "kestrel-pas-client", new Subscription().setReason("Prior authorization decisions"));

    assertThat(stored.id()).isEqualTo("42");
    assertThat(stored.owner()).isEqualTo("kestrel-pas-client");
    assertThat(stored.subscription().getIdPart()).isEqualTo("42");
    assertThat(transactionRequests.getFirst().getUrl()).isEqualTo("Binary");
    Binary binary = created.getFirst();
    assertThat(binary.getMeta().getTag(SUBSCRIPTION_TAG, "registered")).isNotNull();
    assertThat(binary.getContentType()).isEqualTo("application/octet-stream");
    assertThat(new String(binary.getData(), StandardCharsets.UTF_8))
        .contains("kestrel-pas-client")
        .contains("Prior authorization decisions");
  }

  @Test
  void readsBackWhatWasSavedAndKeepsTheEventCount() {
    captureWrites("Binary/7");
    PasSubscriptionStore.Stored stored =
        store.create("kestrel-pas-client", new Subscription().setReason("Decisions"));
    store.save(stored.withEvents(3));
    Binary saved = updated.getFirst();
    when(client.read().resource(Binary.class).withId("7").execute()).thenReturn(saved);

    PasSubscriptionStore.Stored found = store.find("7").orElseThrow();

    assertThat(transactionRequests.getLast().getMethod()).isEqualTo(Bundle.HTTPVerb.PUT);
    assertThat(transactionRequests.getLast().getUrl()).isEqualTo("Binary/7");
    assertThat(saved.getMeta().getTag(SUBSCRIPTION_TAG, "registered")).isNotNull();
    assertThat(found.owner()).isEqualTo("kestrel-pas-client");
    assertThat(found.events()).isEqualTo(3);
    assertThat(found.subscription().getIdPart()).isEqualTo("7");
    assertThat(found.subscription().getReason()).isEqualTo("Decisions");
  }

  @Test
  void aBinaryWithoutTheSubscriptionTagIsNotASubscription() {
    Binary other = new Binary().setContentType("application/pdf").setData(new byte[] {1});
    other.setId("8");
    when(client.read().resource(Binary.class).withId("8").execute()).thenReturn(other);
    when(client.read().resource(Binary.class).withId("9").execute())
        .thenThrow(new ResourceNotFoundException("gone"));

    assertThat(store.find("8")).isEmpty();
    assertThat(store.find("9")).isEmpty();
  }

  @Test
  void deletesById() {
    store.delete("7");

    verify(client.delete()).resourceById("Binary", "7");
  }

  @Test
  void listsEverySubscriptionAcrossPages() {
    captureWrites("Binary/1");
    store.create("kestrel-pas-client", new Subscription());
    captureWrites("Binary/2");
    store.create("other-client", new Subscription());
    Bundle first = new Bundle();
    first.addEntry().setResource(created.get(0));
    first.addLink().setRelation(Bundle.LINK_NEXT).setUrl("http://hapi/next");
    Bundle second = new Bundle();
    second.addEntry().setResource(created.get(1));
    searchReturns(first, second);

    List<PasSubscriptionStore.Stored> all = store.all();

    assertThat(all)
        .extracting(PasSubscriptionStore.Stored::owner)
        .containsExactly("kestrel-pas-client", "other-client");
  }

  @Test
  void keepsTheResponseContextAtAnIdDerivedFromTheClaimId() {
    captureWrites("Binary/5");
    Bundle response = new Bundle().setType(Bundle.BundleType.COLLECTION);
    response.setId("kept-response");

    store.saveResponseContext("claim-1", response);

    assertThat(created).isEmpty();
    Binary binary = updated.getFirst();
    assertThat(binary.getIdElement().getIdPart()).isEqualTo("pas-context-claim-1");
    assertThat(binary.getContentType()).isEqualTo("application/octet-stream");
    when(client.read().resource(Binary.class).withId("pas-context-claim-1").execute())
        .thenReturn(binary);

    assertThat(store.findResponseContext("claim-1").orElseThrow().getIdPart())
        .isEqualTo("kept-response");
  }

  @Test
  void noContextIsFoundForAnUnknownOrDeletedClaim() {
    when(client.read().resource(Binary.class).withId("pas-context-claim-404").execute())
        .thenThrow(new ResourceNotFoundException("missing"));
    when(client.read().resource(Binary.class).withId("pas-context-claim-410").execute())
        .thenThrow(new ResourceGoneException("deleted"));

    assertThat(store.findResponseContext("claim-404")).isEmpty();
    assertThat(store.findResponseContext("claim-410")).isEmpty();
  }
}
