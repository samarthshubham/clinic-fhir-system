package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.UriClientParam;
import io.github.samarthshubham.payer.mapper.PageMapper;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.MetadataResource;
import org.springframework.stereotype.Component;

/** Conformance resources in the payer HAPI, looked up by canonical ({@code url} or url|version). */
@Component
public class CanonicalResources {

  private static final int MAX_RESULTS = 100;
  private static final UriClientParam URL = new UriClientParam("url");

  private final IGenericClient fhirClient;

  public CanonicalResources(IGenericClient fhirClient) {
    this.fhirClient = fhirClient;
  }

  <T extends MetadataResource> List<T> search(Class<T> type, Collection<String> canonicals) {
    List<String> urls =
        canonicals.stream().map(CanonicalResources::withoutVersion).distinct().toList();
    if (urls.isEmpty()) {
      return List.of();
    }
    Bundle bundle =
        fhirClient
            .search()
            .forResource(type)
            .where(URL.matches().values(urls))
            .count(MAX_RESULTS)
            .returnBundle(Bundle.class)
            .execute();
    return PageMapper.resources(bundle, type);
  }

  <T extends MetadataResource> Optional<T> find(Class<T> type, String canonical) {
    return Optional.ofNullable(matching(search(type, List.of(canonical)), canonical));
  }

  static <T extends MetadataResource> T matching(List<T> resources, String canonical) {
    String url = withoutVersion(canonical);
    String version =
        canonical.contains("|") ? canonical.substring(canonical.indexOf('|') + 1) : null;
    return resources.stream()
        .filter(resource -> url.equals(resource.getUrl()))
        .filter(resource -> version == null || version.equals(resource.getVersion()))
        .findFirst()
        .orElse(null);
  }

  static String canonical(MetadataResource resource) {
    return resource.hasVersion()
        ? resource.getUrl() + "|" + resource.getVersion()
        : resource.getUrl();
  }

  private static String withoutVersion(String canonical) {
    int bar = canonical.indexOf('|');
    return bar < 0 ? canonical : canonical.substring(0, bar);
  }
}
