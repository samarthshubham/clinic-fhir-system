package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import io.github.samarthshubham.payer.exception.PriorAuthConflictException;
import io.github.samarthshubham.payer.mapper.MemberMapper;
import java.time.Clock;
import org.hl7.fhir.r4.model.Claim;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Meta;
import org.hl7.fhir.r4.model.Patient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class CdexRequestService {

  static final String SUBMITTER_SYSTEM =
      "http://praxishealthplan.example/fhir/CodeSystem/pas-submitter";
  static final String DELIVERED_SYSTEM =
      "http://praxishealthplan.example/fhir/CodeSystem/cdex-delivery";
  static final String DELIVERED = "requested";
  private static final String CLINIC_CLAIM_SYSTEM = "http://praxis.clinic/fhir/identifier/claim";

  private final IGenericClient fhir;
  private final CdexTaskDelivery delivery;
  private final Clock clock;
  private final String clinicNpi;
  private final String payerId;
  private final String submissionUrl;

  public CdexRequestService(
      IGenericClient fhir,
      CdexTaskDelivery delivery,
      Clock clock,
      @Value("${payer.cdex.clinic-npi}") String clinicNpi,
      @Value("${payer.cdex.payer-id}") String payerId,
      @Value("${payer.cdex.submission-url}") String submissionUrl) {
    this.fhir = fhir;
    this.delivery = delivery;
    this.clock = clock;
    this.clinicNpi = clinicNpi;
    this.payerId = payerId;
    this.submissionUrl = submissionUrl;
  }

  boolean canRequest(Claim claim, ClaimResponse response) {
    Identifier submittingProvider = claim.getProvider().getIdentifier();
    Identifier member = claim.getPatient().getIdentifier();
    return claim.getMeta().getTag(DELIVERED_SYSTEM, CdexAttachmentService.RECEIVED) == null
        && delivery.enabled()
        && !clinicNpi.isBlank()
        && !submissionUrl.isBlank()
        && claim.getMeta().getTag(SUBMITTER_SYSTEM, "clinic-api") != null
        && CdexTaskBuilder.NPI.equals(submittingProvider.getSystem())
        && clinicNpi.equals(submittingProvider.getValue())
        && MemberMapper.MEMBER_ID_SYSTEM.equals(member.getSystem())
        && member.hasValue()
        && response.hasPreAuthRef()
        && claimIdentifier(claim) != null;
  }

  static boolean requested(Claim claim) {
    return claim.getMeta().getTag(DELIVERED_SYSTEM, DELIVERED) != null
        && claim.getMeta().getTag(DELIVERED_SYSTEM, CdexAttachmentService.RECEIVED) == null;
  }

  void request(Claim claim, ClaimResponse response) {
    if (!canRequest(claim, response)) {
      throw new PriorAuthConflictException();
    }
    if (requested(claim)) {
      return;
    }
    Patient patient =
        fhir.read()
            .resource(Patient.class)
            .withId(claim.getPatient().getReferenceElement().getIdPart())
            .execute();
    Identifier member = claim.getPatient().getIdentifier();
    if (!patient.hasName()
        || !patient.hasBirthDate()
        || patient.getIdentifier().stream()
            .noneMatch(
                id ->
                    member.getSystem().equals(id.getSystem())
                        && member.getValue().equals(id.getValue()))) {
      throw new PriorAuthConflictException();
    }
    delivery.send(
        CdexTaskBuilder.build(
            claimIdentifier(claim),
            response.getPreAuthRef(),
            patient,
            member,
            clinicNpi,
            payerId,
            submissionUrl,
            clock.instant()));
    var tag = new Meta().addTag(DELIVERED_SYSTEM, DELIVERED, null);
    fhir.meta()
        .add()
        .onResource(claim.getIdElement().toUnqualifiedVersionless())
        .meta(tag)
        .execute();
    claim.getMeta().addTag(DELIVERED_SYSTEM, DELIVERED, null);
  }

  private static Identifier claimIdentifier(Claim claim) {
    return claim.getIdentifier().stream()
        .filter(id -> CLINIC_CLAIM_SYSTEM.equals(id.getSystem()))
        .filter(id -> id.hasValue() && id.getValue().matches("PX-PA-[A-Za-z0-9.-]{1,64}"))
        .findFirst()
        .orElse(null);
  }
}
