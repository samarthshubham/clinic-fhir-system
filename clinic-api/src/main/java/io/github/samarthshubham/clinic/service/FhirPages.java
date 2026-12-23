package io.github.samarthshubham.clinic.service;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import java.util.ArrayList;
import java.util.List;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Resource;

public final class FhirPages {

  private FhirPages() {}

  public static <R extends Resource> List<R> resources(
      IGenericClient fhirClient, Bundle first, Class<R> type) {
    List<R> resources = new ArrayList<>();
    for (Bundle page = first; ; page = fhirClient.loadPage().next(page).execute()) {
      page.getEntry().stream()
          .map(Bundle.BundleEntryComponent::getResource)
          .filter(type::isInstance)
          .map(type::cast)
          .forEach(resources::add);
      if (page.getLink(Bundle.LINK_NEXT) == null) {
        return resources;
      }
    }
  }
}
