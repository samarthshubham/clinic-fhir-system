package io.github.samarthshubham.payer.support;

import ca.uhn.fhir.context.FhirContext;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.Reference;

/** The PAS packaging rules the Inferno PAS kit applies to request and response Bundles. */
public final class PasBundleRules {

  private static final Pattern URN_UUID =
      Pattern.compile(
          "urn:uuid:[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
  private static final Pattern HTTP_URL = Pattern.compile("https?://\\S+");

  private PasBundleRules() {}

  public static List<String> invalidFullUrls(Bundle bundle) {
    return bundle.getEntry().stream()
        .map(Bundle.BundleEntryComponent::getFullUrl)
        .filter(
            url ->
                url == null
                    || !(HTTP_URL.matcher(url).matches() || URN_UUID.matcher(url).matches()))
        .toList();
  }

  public static List<String> referencesWithoutExactlyOneEntry(Bundle bundle, boolean request) {
    String anchor =
        request
            ? bundle.getEntry().getFirst().getFullUrl()
            : bundle.getEntry().getLast().getFullUrl();
    String base = baseOf(anchor);
    List<String> problems = new ArrayList<>();
    for (Bundle.BundleEntryComponent entry : bundle.getEntry()) {
      Reference answeredClaim =
          entry.getResource() instanceof ClaimResponse response ? response.getRequest() : null;
      for (Reference reference :
          FhirContext.forR4Cached()
              .newTerser()
              .getAllPopulatedChildElementsOfType(entry.getResource(), Reference.class)) {
        if (!reference.hasReference() || reference.getReference().startsWith("#")) {
          continue;
        }
        if (reference == answeredClaim) {
          continue;
        }
        String target = absolute(reference.getReference(), base);
        long matches =
            bundle.getEntry().stream().filter(other -> target.equals(other.getFullUrl())).count();
        if (matches != 1) {
          problems.add(entry.getResource().fhirType() + " -> " + target + " x" + matches);
        }
      }
    }
    return problems;
  }

  private static String absolute(String reference, String base) {
    if (base.isEmpty() || reference.startsWith("urn:uuid:") || URI.create(reference).isAbsolute()) {
      return reference;
    }
    return base + "/" + reference;
  }

  private static String baseOf(String fullUrl) {
    if (fullUrl == null || !HTTP_URL.matcher(fullUrl).matches()) {
      return "";
    }
    return fullUrl.substring(0, fullUrl.lastIndexOf('/', fullUrl.lastIndexOf('/') - 1));
  }
}
