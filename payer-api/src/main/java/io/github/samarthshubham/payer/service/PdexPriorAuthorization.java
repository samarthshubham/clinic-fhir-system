package io.github.samarthshubham.payer.service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Claim;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.ExplanationOfBenefit;

/** The member's view of a PAS decision, published in the same transaction as the decision. */
final class PdexPriorAuthorization {
  static final String PROFILE =
      "http://hl7.org/fhir/us/davinci-pdex/StructureDefinition/pdex-priorauthorization";
  private static final String PDEX = "http://hl7.org/fhir/us/davinci-pdex/StructureDefinition/";
  private static final String PAS_HCPCS = "http://www.cms.gov/Medicare/Coding/HCPCSReleaseCodeSets";
  private static final String PDEX_HCPCS =
      "https://www.cms.gov/Medicare/Coding/HCPCSReleaseCodeSets";
  private static final String DATA_ABSENT_REASON =
      "http://terminology.hl7.org/CodeSystem/data-absent-reason";
  private static final Set<String> PROCEDURE_SYSTEMS =
      Set.of(
          "http://www.ama-assn.org/go/cpt",
          PDEX_HCPCS,
          "https://www.cms.gov/Medicare/Medicare-Fee-for-Service-Payment/ProspMedicareFeeSvcPmtGen/HIPPSCodes");
  private static final String ID_SYSTEM =
      QuestionnairePackageService.PAYER_BASE + "/identifier/member-authorization";

  static void publish(Bundle transaction, Claim claim, ClaimResponse response, boolean initial) {
    // A PAS request for an unknown member can retain a provider-side patient reference.
    if (!claim.getPatient().getReferenceElement().hasResourceType()
        || !"Patient".equals(claim.getPatient().getReferenceElement().getResourceType())
        || claim.getPatient().getReferenceElement().hasBaseUrl()) return;
    String source =
        claim.getIdentifier().stream()
            .filter(i -> i.hasSystem() && i.hasValue())
            .findFirst()
            .map(id -> id.getSystem() + "|" + id.getValue())
            .orElseGet(() -> "Claim/" + claim.getIdElement().getIdPart());
    String key =
        UUID.nameUUIDFromBytes((source + "|pdex").getBytes(StandardCharsets.UTF_8)).toString();
    ExplanationOfBenefit eob = new ExplanationOfBenefit();
    eob.getMeta().addProfile(PROFILE);
    eob.addIdentifier().setSystem(ID_SYSTEM).setValue(key);
    eob.setStatus(ExplanationOfBenefit.ExplanationOfBenefitStatus.ACTIVE);
    eob.setType(claim.getType().copy());
    eob.setUse(ExplanationOfBenefit.Use.PREAUTHORIZATION);
    eob.setPatient(claim.getPatient().copy());
    eob.setInsurer(claim.getInsurer().copy());
    eob.setProvider(claim.getProvider().copy());
    eob.setCreatedElement(response.getCreatedElement().copy());
    eob.setOutcome(ExplanationOfBenefit.RemittanceOutcome.fromCode(response.getOutcome().toCode()));
    eob.setDisposition(response.getDisposition());
    eob.addPreAuthRef(response.getPreAuthRef());
    for (var coverage : claim.getInsurance())
      eob.addInsurance().setFocal(coverage.getFocal()).setCoverage(coverage.getCoverage().copy());
    for (var line : claim.getItem()) {
      var item =
          eob.addItem()
              .setSequence(line.getSequence())
              .setProductOrService(procedure(line.getProductOrService()));
      if (line.hasQuantity()) item.setQuantity(line.getQuantity().copy());
      if (line.hasServiced()) item.setServiced(line.getServiced().copy());
      response.getItem().stream()
          .filter(r -> r.getItemSequence() == line.getSequence())
          .flatMap(r -> r.getAdjudication().stream())
          .forEach(
              action -> {
                var decision = item.addAdjudication().setCategory(action.getCategory().copy());
                if (line.hasNet()) decision.setAmount(line.getNet().copy());
                else
                  decision
                      .getAmount()
                      .addExtension(
                          "http://hl7.org/fhir/StructureDefinition/data-absent-reason",
                          new CodeType("unknown"));
                if (action.hasReason()) decision.setReason(action.getReason().copy());
                var pas = action.getExtensionByUrl(ClaimSubmitService.REVIEW_ACTION);
                if (pas != null) {
                  var review = decision.addExtension().setUrl(PDEX + "extension-reviewAction");
                  for (var child : pas.getExtension()) {
                    var ext = child.copy();
                    if (ClaimSubmitService.REVIEW_ACTION_CODE.equals(ext.getUrl()))
                      ext.setUrl(PDEX + "extension-reviewActionCode");
                    review.addExtension(ext);
                  }
                  decision.addExtension(
                      PDEX + "base-ext-when-adjudicated", response.getCreatedElement().copy());
                }
              });
    }
    for (var info : claim.getSupportingInfo()) {
      if (info.hasValueReference()
          && info.getCategory()
              .hasCoding(
                  "http://hl7.org/fhir/us/davinci-pas/CodeSystem/PASSupportingInfoType",
                  "additionalInformation"))
        eob.addSupportingInfo()
            .setSequence(info.getSequence())
            .setCategory(info.getCategory().copy())
            .setValue(info.getValue().copy());
    }
    String match = "identifier=" + URLEncoder.encode(ID_SYSTEM + "|" + key, StandardCharsets.UTF_8);
    var request =
        transaction.addEntry().setFullUrl("urn:uuid:" + key).setResource(eob).getRequest();
    if (initial)
      request.setMethod(Bundle.HTTPVerb.POST).setUrl("ExplanationOfBenefit").setIfNoneExist(match);
    else request.setMethod(Bundle.HTTPVerb.PUT).setUrl("ExplanationOfBenefit?" + match);
  }

  private static CodeableConcept procedure(CodeableConcept service) {
    CodeableConcept procedure = new CodeableConcept().setText(service.getText());
    for (Coding coding : service.getCoding()) {
      String system = coding.getSystem();
      if (PAS_HCPCS.equals(system)) {
        procedure.addCoding(coding.copy().setSystem(PDEX_HCPCS));
      } else if ((system != null && PROCEDURE_SYSTEMS.contains(system))
          || (DATA_ABSENT_REASON.equals(system) && "not-applicable".equals(coding.getCode()))) {
        procedure.addCoding(coding.copy());
      }
    }
    if (!procedure.hasCoding()) {
      procedure.addCoding(new Coding(DATA_ABSENT_REASON, "not-applicable", "Not Applicable"));
      if (!procedure.hasText()) {
        service.getCoding().stream()
            .filter(Coding::hasDisplay)
            .findFirst()
            .ifPresent(coding -> procedure.setText(coding.getDisplay()));
      }
    }
    return procedure;
  }

  private PdexPriorAuthorization() {}
}
