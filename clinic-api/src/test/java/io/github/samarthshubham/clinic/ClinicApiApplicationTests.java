package io.github.samarthshubham.clinic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockingDetails;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import io.github.samarthshubham.clinic.support.FhirClientStub;
import org.hl7.fhir.r4.model.Subscription;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.convention.TestBean;

@SpringBootTest
class ClinicApiApplicationTests {

  private static final FhirClientStub FHIR = new FhirClientStub();

  @TestBean private IGenericClient fhirClient;

  static IGenericClient fhirClient() {
    return FHIR.client();
  }

  @Test
  void startupRegistersTheAlertSubscriptionOnTheTestClient() {
    assertThat(mockingDetails(fhirClient).isMock()).isTrue();
    assertThat(FHIR.updated()).filteredOn(Subscription.class::isInstance).hasSize(1);
  }
}
