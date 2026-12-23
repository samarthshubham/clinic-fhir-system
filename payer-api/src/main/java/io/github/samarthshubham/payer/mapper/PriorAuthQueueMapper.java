package io.github.samarthshubham.payer.mapper;

import io.github.samarthshubham.payer.dto.PriorAuthQueueItem;
import java.time.Duration;
import java.time.Instant;
import org.hl7.fhir.r4.model.Claim;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Patient;
import org.springframework.stereotype.Component;

@Component
public class PriorAuthQueueMapper {

  public PriorAuthQueueItem toItem(
      Claim claim,
      ClaimResponse response,
      Patient patient,
      boolean expedited,
      Instant deadline,
      Duration remaining,
      String outcome,
      Instant decidedAt) {
    CodeableConcept service = claim.getItemFirstRep().getProductOrService();
    Coding coding = service.getCodingFirstRep();
    return new PriorAuthQueueItem(
        claim.getIdPart(),
        response.getPreAuthRef(),
        MemberMapper.memberId(patient),
        patient.getNameFirstRep().getNameAsSingleString(),
        MemberMapper.service(service),
        expedited,
        deadline,
        remaining.getSeconds(),
        remaining.isNegative(),
        coding.getCode(),
        coding.getSystem(),
        claim.getProvider().getDisplay(),
        outcome,
        decidedAt);
  }
}
