package io.github.samarthshubham.payer.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import io.github.samarthshubham.payer.exception.PriorAuthConflictException;
import io.github.samarthshubham.payer.mapper.MemberMapper;
import java.time.Clock;
import org.hl7.fhir.r4.model.Claim;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Meta;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Task;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CdexRequestServiceTest {

  private final IGenericClient fhir = mock(IGenericClient.class, RETURNS_DEEP_STUBS);
  private final CdexTaskDelivery delivery = mock(CdexTaskDelivery.class);
  private final CdexRequestService service =
      new CdexRequestService(
          fhir,
          delivery,
          Clock.systemUTC(),
          "1987654328",
          "PHP01",
          "https://payer.example/fhir/Claim/$submit-attachment");
  private final Identifier member =
      new Identifier().setSystem(MemberMapper.MEMBER_ID_SYSTEM).setValue("test-member");
  private final Claim claim = new Claim();
  private final ClaimResponse response = new ClaimResponse().setPreAuthRef("PHP-PA-00001");

  @BeforeEach
  void setUp() {
    claim.setId("Claim/c1");
    claim
        .addIdentifier()
        .setSystem("http://praxis.clinic/fhir/identifier/claim")
        .setValue("PX-PA-order1");
    claim.setPatient(new Reference("Patient/m1").setIdentifier(member.copy()));
    claim.setProvider(
        new Reference()
            .setIdentifier(new Identifier().setSystem(CdexTaskBuilder.NPI).setValue("1987654328")));
    claim.getMeta().addTag(CdexRequestService.SUBMITTER_SYSTEM, "clinic-api", null);
    when(delivery.enabled()).thenReturn(true);
  }

  @Test
  void sendsToTheEnrolledProviderAndPersistsReceiptAfterDelivery() {
    var patient = patient(member);
    when(fhir.read().resource(Patient.class).withId("m1").execute()).thenReturn(patient);

    service.request(claim, response);
    assertThat(service.requested(claim)).isTrue();
    verify(fhir.meta().add().onResource(new IdType("Claim/c1"))).meta(any(Meta.class));
    var task = ArgumentCaptor.forClass(Task.class);
    verify(delivery).send(task.capture());
    assertThat(task.getValue().getReasonReference().getIdentifier().getValue())
        .isEqualTo("PX-PA-order1");

    service.request(claim, response);
    verify(delivery).send(any(Task.class));
  }

  @Test
  void rejectsUnknownClientProviderOrMember() {
    claim.getMeta().getTag().clear();
    assertThatThrownBy(() -> service.request(claim, response))
        .isInstanceOf(PriorAuthConflictException.class);
    claim.getMeta().addTag(CdexRequestService.SUBMITTER_SYSTEM, "clinic-api", null);
    claim.getProvider().getIdentifier().setValue("not-the-provider");
    assertThatThrownBy(() -> service.request(claim, response))
        .isInstanceOf(PriorAuthConflictException.class);
    claim.getProvider().getIdentifier().setValue("1987654328");
    when(fhir.read().resource(Patient.class).withId("m1").execute())
        .thenReturn(patient(member.copy().setValue("wrong-member")));
    assertThatThrownBy(() -> service.request(claim, response))
        .isInstanceOf(PriorAuthConflictException.class);
    verify(delivery, never()).send(any(Task.class));
  }

  private static Patient patient(Identifier id) {
    var patient = new Patient();
    patient.addIdentifier(id);
    patient.addName().setFamily("Example");
    patient.setBirthDateElement(new DateType("2001-01-01"));
    return patient;
  }
}
