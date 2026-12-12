package io.github.samarthshubham.payer.support;

import static io.github.samarthshubham.payer.support.GoldenFhir.fixture;
import static org.assertj.core.api.Assertions.assertThat;

import org.hl7.fhir.r4.model.Bundle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PasFixtureBundlesTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "request-mri.json",
        "request-mri-with-documents.json",
        "request-cgm.json",
        "request-cardiac-stress-test.json",
        "request-polysomnography.json",
        "inquire-request.json"
      })
  void everyRequestReferenceResolvesToOneEntryAndFullUrlsAreValid(String name) {
    Bundle bundle = fixture(Bundle.class, "pas/" + name);

    assertThat(PasBundleRules.invalidFullUrls(bundle)).isEmpty();
    assertThat(PasBundleRules.referencesWithoutExactlyOneEntry(bundle, true)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"response-approved.json", "response-denied.json", "response-pended.json"})
  void everyResponseReferenceResolvesToOneEntry(String name) {
    Bundle bundle = fixture(Bundle.class, "pas/" + name);

    assertThat(PasBundleRules.invalidFullUrls(bundle)).isEmpty();
    assertThat(PasBundleRules.referencesWithoutExactlyOneEntry(bundle, false)).isEmpty();
  }
}
