package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.support.GoldenFhir.fixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import io.github.samarthshubham.payer.support.FhirClientStub;
import io.github.samarthshubham.payer.support.HomeOxygenForm;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.ValueSet;
import org.hl7.fhir.r4.model.ValueSet.ValueSetExpansionContainsComponent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ValueSetExpansionServiceTest {

  private final FhirClientStub payerHapi = new FhirClientStub();
  private final ValueSetExpansionService service =
      new ValueSetExpansionService(
          payerHapi.client(),
          new CanonicalResources(payerHapi.client()),
          Clock.fixed(Instant.parse("2026-12-23T08:20:00Z"), ZoneOffset.UTC));

  @BeforeEach
  void storeTheIndications() {
    HomeOxygenForm.store(payerHapi);
  }

  @Test
  void listedCodesAreExpandedAsOfNow() {
    ValueSet expanded = service.expand(HomeOxygenForm.INDICATIONS + "|1.0.0", null);

    assertThat(expanded.getUrl()).isEqualTo(HomeOxygenForm.INDICATIONS);
    assertThat(expanded.getExpansion().getTimestampElement().getValueAsString())
        .isEqualTo("2026-12-23T08:20:00+00:00");
    assertThat(expanded.getExpansion().getTotal()).isEqualTo(5);
    assertThat(expanded.getExpansion().getContains())
        .extracting(ValueSetExpansionContainsComponent::getCode)
        .contains("13645005", "70995007");
    assertThat(payerHapi.operationInputs()).isEmpty();
  }

  @Test
  void filterNarrowsTheCodesAndIsRecorded() {
    ValueSet expanded = service.expand(HomeOxygenForm.INDICATIONS, "PULMONARY fib");

    assertThat(expanded.getExpansion().getContains())
        .extracting(ValueSetExpansionContainsComponent::getDisplay)
        .containsExactly("Idiopathic pulmonary fibrosis");
    assertThat(expanded.getExpansion().getTotal()).isEqualTo(1);
    assertThat(expanded.getExpansion().getParameterFirstRep().getName()).isEqualTo("filter");
    assertThat(expanded.getExpansion().getParameterFirstRep().getValue().primitiveValue())
        .isEqualTo("PULMONARY fib");
  }

  @Test
  void valueSetWithoutListedCodesIsExpandedByThePayerHapiWithoutInactiveCodes() {
    ValueSet wholeSystem = indications();
    wholeSystem.getCompose().getIncludeFirstRep().setConcept(null);
    payerHapi.givenSearchResult(ValueSet.class, FhirClientStub.bundleOf(wholeSystem));
    ValueSet fromHapi = wholeSystem.copy();
    fromHapi.getExpansion().setTotal(5).setTimestamp(null);
    ValueSetExpansionContainsComponent parent = fromHapi.getExpansion().getContains().getFirst();
    parent.setInactive(true).addContains().setCode("child");
    payerHapi.givenOperationResult(() -> fromHapi);

    ValueSet expanded = service.expand(HomeOxygenForm.INDICATIONS, "fib");

    Parameters input = (Parameters) payerHapi.operationInputs().getFirst();
    assertThat(input.getParameterValue("url").primitiveValue())
        .isEqualTo(HomeOxygenForm.INDICATIONS);
    assertThat(input.getParameterValue("valueSetVersion").primitiveValue()).isEqualTo("1.0.0");
    assertThat(input.getParameterValue("filter").primitiveValue()).isEqualTo("fib");
    assertThat(expanded.getExpansion().getContains())
        .extracting(ValueSetExpansionContainsComponent::getCode)
        .contains("child")
        .doesNotContain("13645005");
    assertThat(expanded.getExpansion().getTotal()).isEqualTo(4);
    assertThat(expanded.getExpansion().getTimestamp())
        .isEqualTo(Instant.parse("2026-12-23T08:20:00Z"));
  }

  @Test
  void valueSetThePayerHapiCannotExpandIsUnprocessable() {
    ValueSet wholeSystem = indications();
    wholeSystem.getCompose().getIncludeFirstRep().setConcept(null);
    payerHapi.givenSearchResult(ValueSet.class, FhirClientStub.bundleOf(wholeSystem));
    payerHapi.givenOperationResult(
        () -> {
          throw new InternalErrorException("CodeSystem is not present");
        });

    assertThatThrownBy(() -> service.expand(HomeOxygenForm.INDICATIONS, null))
        .isInstanceOf(UnprocessableEntityException.class)
        .hasMessageContaining("cannot expand " + HomeOxygenForm.INDICATIONS + "|1.0.0");
  }

  @Test
  void unknownValueSetOrVersionIsNotFound() {
    assertThatThrownBy(() -> service.expand(HomeOxygenForm.INDICATIONS + "|2.0.0", null))
        .isInstanceOf(ResourceNotFoundException.class)
        .hasMessageContaining(HomeOxygenForm.INDICATIONS + "|2.0.0");
  }

  private static ValueSet indications() {
    return fixture(ValueSet.class, "terminology/valuesets/valueset-home-oxygen-indications.json");
  }
}
