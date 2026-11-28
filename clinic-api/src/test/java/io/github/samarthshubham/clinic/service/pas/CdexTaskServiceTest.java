package io.github.samarthshubham.clinic.service.pas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.ITransaction;
import ca.uhn.fhir.rest.gclient.ITransactionTyped;
import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import io.github.samarthshubham.clinic.mapper.FlagMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Flag;
import org.hl7.fhir.r4.model.Task;
import org.hl7.fhir.r4.model.UrlType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CdexTaskServiceTest {

  private final IGenericClient fhir = mock(IGenericClient.class);
  private final PasDecisionService decisions = mock(PasDecisionService.class);
  private final CdexTaskService service =
      new CdexTaskService(
          fhir,
          decisions,
          new FlagMapper(),
          "PHP01",
          "http://praxishealthplan.example/fhir/Claim/$submit-attachment");
  private Task task;

  @BeforeEach
  void loadFixture() throws IOException {
    try (var input = getClass().getResourceAsStream("/fixtures/davinci/cdex/task-request.json")) {
      task =
          FhirContext.forR4Cached()
              .newJsonParser()
              .parseResource(Task.class, new String(input.readAllBytes(), StandardCharsets.UTF_8));
    }
  }

  @Test
  void storesTaskAndPatientInboxFlagTogetherAndUsesConditionalIdentifiers() {
    givenMatchingAuthorization();
    var transaction = mock(ITransaction.class);
    @SuppressWarnings("unchecked")
    ITransactionTyped<Bundle> typed = mock(ITransactionTyped.class);
    when(fhir.transaction()).thenReturn(transaction);
    when(transaction.withBundle(any(Bundle.class))).thenReturn(typed);
    var result = new Bundle().setType(Bundle.BundleType.TRANSACTIONRESPONSE);
    result.addEntry().getResponse().setLocation("Task/t1/_history/1").setStatus("201 Created");
    when(typed.execute()).thenReturn(result);

    assertThat(service.receive(task))
        .isEqualTo(new CdexTaskService.StoredTask("Task/t1/_history/1", true));
    var captured = ArgumentCaptor.forClass(Bundle.class);
    verify(transaction).withBundle(captured.capture());
    assertThat(captured.getValue().getEntry()).hasSize(2);
    var entry = captured.getValue().getEntryFirstRep();
    assertThat(entry.getResource()).isInstanceOf(Task.class);
    assertThat(entry.getRequest().getIfNoneExist()).endsWith("|PHP-PA-CDX4827-documents");
    var alert = captured.getValue().getEntry().get(1);
    assertThat(alert.getRequest().hasIfNoneExist()).isTrue();
    var flag = (Flag) alert.getResource();
    assertThat(flag.getSubject().getReference()).isEqualTo("Patient/p1");
    assertThat(flag.getCode().getText()).isEqualTo("Prior authorization documents requested");

    result.getEntryFirstRep().getResponse().setStatus("200 OK");
    assertThat(service.receive(task).created()).isFalse();
    result.getEntryFirstRep().getResponse().setLocation(null);
    assertThatThrownBy(() -> service.receive(task)).isInstanceOf(InternalErrorException.class);
  }

  @Test
  void rejectsAnUnmatchedMemberOrAuthorizationBeforeStorage() {
    assertThatThrownBy(() -> service.receive(task))
        .isInstanceOf(CdexTaskService.InvalidTaskException.class)
        .hasMessageContaining("does not match");
    verifyNoInteractions(fhir);
  }

  @Test
  void rejectsAnEndpointOutsideTheConfiguredPayerAndInvalidShape() {
    var url = task.getInput().get(1);
    var configured = url.getValue();
    url.setValue(new UrlType("https://other.example/fhir/Claim/$submit-attachment"));
    assertThatThrownBy(() -> service.receive(task))
        .isInstanceOf(CdexTaskService.InvalidTaskException.class);
    url.setValue(configured);
    task.setIntent(Task.TaskIntent.PROPOSAL);
    assertThatThrownBy(() -> service.receive(task))
        .isInstanceOf(CdexTaskService.InvalidTaskException.class);
    verifyNoInteractions(decisions, fhir);
  }

  private void givenMatchingAuthorization() {
    when(decisions.documentRequestPatient(
            "PX-PA-example-4827", "PHP-PA-CDX4827-documents", "PHP-DEMO-4827", "1987654328"))
        .thenReturn(Optional.of("Patient/p1"));
  }
}
