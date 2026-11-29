package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.ResourceVersionConflictException;
import io.github.samarthshubham.payer.mapper.MemberMapper;
import io.github.samarthshubham.payer.mapper.PageMapper;
import io.github.samarthshubham.payer.service.AuditEventService.InteropAudit;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.hl7.fhir.r4.model.Attachment;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Claim;
import org.hl7.fhir.r4.model.ClaimResponse;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DocumentReference;
import org.hl7.fhir.r4.model.Enumerations.DocumentReferenceStatus;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Parameters.ParametersParameterComponent;
import org.hl7.fhir.r4.model.Reference;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class CdexAttachmentService {
  static final String RECEIVED = "received";
  private static final String DOCUMENT_SYSTEM =
      "http://praxishealthplan.example/fhir/identifier/cdex-document";
  private static final String REQUEST_SUFFIX = "-documents";
  private static final String PARAMETERS_PROFILE =
      "http://hl7.org/fhir/us/davinci-cdex/StructureDefinition/cdex-parameters-submit-attachment";
  private static final String DOCUMENT_PROFILE =
      "http://hl7.org/fhir/us/davinci-pas/StructureDefinition/profile-documentreference";
  private static final String PAS = "http://hl7.org/fhir/us/davinci-pas/StructureDefinition/";

  private final IGenericClient fhir;
  private final ClaimInquiryService inquiry;
  private final AuditEventService audit;
  private final String payerId;
  private final String clinicNpi;

  public CdexAttachmentService(
      IGenericClient fhir,
      ClaimInquiryService inquiry,
      AuditEventService audit,
      @Value("${payer.cdex.payer-id}") String payerId,
      @Value("${payer.cdex.clinic-npi}") String clinicNpi) {
    this.fhir = fhir;
    this.inquiry = inquiry;
    this.audit = audit;
    this.payerId = payerId;
    this.clinicNpi = clinicNpi;
  }

  public void submit(Parameters parameters, String clientId) {
    String claimReference = null;
    int status = 500;
    try {
      if (!"clinic-api".equals(clientId)) {
        throw new ForbiddenOperationException(
            "The client is not enrolled for document submissions");
      }
      var input = parse(parameters);
      var claim = matchClaim(input, clientId);
      claimReference = ClaimSubmitService.referenceOf(claim);
      store(claim, input);
      status = 200;
    } catch (ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException ex) {
      status = ex.getStatusCode();
      throw ex;
    } finally {
      audit.record(
          new InteropAudit(
              "Claim/$submit-attachment",
              null,
              clientId,
              status,
              claimReference == null ? List.of() : List.of(claimReference)));
    }
  }

  private Submission parse(Parameters request) {
    var parts = request.getParameter();
    Identifier association = identifier(parts, "TrackingId", CdexTaskBuilder.CASE_SYSTEM);
    Identifier payer = identifier(parts, "PayerId", CdexTaskBuilder.PAYER_SYSTEM);
    Identifier clinic = identifier(parts, "OrganizationId", CdexTaskBuilder.NPI);
    Identifier member = identifier(parts, "MemberId", MemberMapper.MEMBER_ID_SYSTEM);
    var attachTo = one(parts, "AttachTo").getValue();
    if (!request.getMeta().hasProfile(PARAMETERS_PROFILE)
        || !(attachTo instanceof CodeType code)
        || !"preauthorization".equals(code.getValue())
        || !payerId.equals(payer.getValue())
        || clinicNpi.isBlank()
        || !clinicNpi.equals(clinic.getValue())
        || !association.getValue().matches("[A-Za-z0-9.-]{1,80}-documents")) {
      throw invalid();
    }
    var finalParts = parts.stream().filter(part -> "Final".equals(part.getName())).toList();
    boolean last = finalParts.isEmpty();
    if (!last) {
      if (finalParts.size() != 1
          || !(finalParts.getFirst().getValue() instanceof BooleanType flag)
          || !flag.hasValue()) {
        throw invalid();
      }
      last = flag.booleanValue();
    }
    var documents =
        parts.stream()
            .filter(part -> "Attachment".equals(part.getName()))
            .map(part -> document(part, member))
            .toList();
    if (documents.isEmpty() || documents.size() > 10) {
      throw invalid();
    }
    var requestId = association.getValue();
    return new Submission(
        requestId.substring(0, requestId.length() - REQUEST_SUFFIX.length()),
        member,
        clinic,
        last,
        documents);
  }

  private static DocumentReference document(ParametersParameterComponent part, Identifier member) {
    if (!(one(part.getPart(), "Code").getValue() instanceof CodeableConcept code)
        || code.getCoding().stream()
            .noneMatch(
                c -> "http://loinc.org".equals(c.getSystem()) && "11506-3".equals(c.getCode()))
        || !(one(part.getPart(), "Content").getResource() instanceof DocumentReference document)
        || document.hasModifierExtension()
        || document.getStatus() != DocumentReferenceStatus.CURRENT
        || document.getSubject().hasReference()
        || !sameIdentifier(document.getSubject().getIdentifier(), member)
        || document.getContent().size() != 1) {
      throw invalid();
    }
    Attachment data = document.getContentFirstRep().getAttachment();
    if (data.hasUrl()
        || !data.hasData()
        || data.getData().length > 262144
        || !"text/plain".equals(data.getContentType())
        || !data.hasTitle()
        || data.getTitle().length() > 250) {
      throw invalid();
    }
    var safe = new DocumentReference().setStatus(DocumentReferenceStatus.CURRENT);
    safe.getMeta().addProfile(DOCUMENT_PROFILE);
    safe.setType(new CodeableConcept(new Coding("http://loinc.org", "11506-3", "Progress note")));
    safe.addCategory(
        new CodeableConcept(
            new Coding(
                "http://hl7.org/fhir/us/core/CodeSystem/us-core-documentreference-category",
                "clinical-note",
                "Clinical Note")));
    safe.addContent()
        .setAttachment(
            new Attachment()
                .setTitle(data.getTitle())
                .setContentType("text/plain")
                .setData(data.getData()));
    return safe;
  }

  private Claim matchClaim(Submission input, String clientId) {
    Bundle result =
        fhir.search()
            .forResource(ClaimResponse.class)
            .where(
                ClaimResponse.IDENTIFIER
                    .exactly()
                    .systemAndIdentifier(
                        ClaimSubmitService.PRIOR_AUTH_SYSTEM, input.authorization()))
            .include(ClaimResponse.INCLUDE_REQUEST)
            .returnBundle(Bundle.class)
            .execute();
    List<Claim> claims =
        PageMapper.resources(result, Claim.class).stream()
            .filter(
                claim ->
                    claim.getUse() == Claim.Use.PREAUTHORIZATION
                        && claim.getStatus() == Claim.ClaimStatus.ACTIVE
                        && claim.getMeta().getTag(CdexRequestService.SUBMITTER_SYSTEM, clientId)
                            != null
                        && claim
                                .getMeta()
                                .getTag(
                                    CdexRequestService.DELIVERED_SYSTEM,
                                    CdexRequestService.DELIVERED)
                            != null
                        && sameIdentifier(claim.getPatient().getIdentifier(), input.member())
                        && localPatient(claim)
                        && sameIdentifier(claim.getProvider().getIdentifier(), input.clinic())
                        && PageMapper.resources(result, ClaimResponse.class).stream()
                            .anyMatch(
                                decision ->
                                    input.authorization().equals(decision.getPreAuthRef())
                                        && !decision.getRequest().getReferenceElement().isAbsolute()
                                        && ClaimSubmitService.referenceOf(claim)
                                            .equals(
                                                decision
                                                    .getRequest()
                                                    .getReferenceElement()
                                                    .toUnqualifiedVersionless()
                                                    .getValue())))
            .toList();
    if (result.getLink(Bundle.LINK_NEXT) != null || claims.size() != 1) {
      throw new ResourceNotFoundException("No matching document request");
    }
    return claims.getFirst();
  }

  private void store(Claim claim, Submission input) {
    var updated = claim.copy();
    String version = claim.getMeta().getVersionId();
    if (version == null) {
      throw conflict();
    }
    var current = inquiry.currentDecision(claim).orElseThrow(CdexAttachmentService::conflict);
    boolean received =
        claim.getMeta().getTag(CdexRequestService.DELIVERED_SYSTEM, RECEIVED) != null;
    boolean pended =
        input.authorization().equals(current.getPreAuthRef())
            && PriorAuthQueueService.isPended(current);
    Set<String> existing = new HashSet<>();
    for (var info : claim.getSupportingInfo()) {
      if (info.getValue() instanceof Reference reference
          && DOCUMENT_SYSTEM.equals(reference.getIdentifier().getSystem())) {
        existing.add(reference.getIdentifier().getValue());
      }
    }
    Bundle transaction = new Bundle().setType(Bundle.BundleType.TRANSACTION);
    int sequence =
        updated.getSupportingInfo().stream()
            .mapToInt(Claim.SupportingInformationComponent::getSequence)
            .max()
            .orElse(0);
    for (DocumentReference document : input.documents()) {
      String key = documentId(input.authorization(), document.getContentFirstRep().getAttachment());
      if (!existing.add(key)) {
        continue;
      }
      if (!pended || received) {
        throw conflict();
      }
      var identifier = new Identifier().setSystem(DOCUMENT_SYSTEM).setValue(key);
      document.addIdentifier(identifier);
      document.setSubject(
          new Reference(claim.getPatient().getReferenceElement().toUnqualifiedVersionless()));
      String fullUrl = "urn:uuid:" + UUID.randomUUID();
      transaction
          .addEntry()
          .setFullUrl(fullUrl)
          .setResource(document)
          .getRequest()
          .setMethod(Bundle.HTTPVerb.POST)
          .setUrl("DocumentReference")
          .setIfNoneExist("identifier=" + DOCUMENT_SYSTEM + "|" + key);
      var info =
          updated
              .addSupportingInfo()
              .setSequence(++sequence)
              .setCategory(
                  new CodeableConcept(
                      new Coding(CdexTaskBuilder.PAS, "additionalInformation", null)))
              .setValue(new Reference(fullUrl).setIdentifier(identifier.copy()));
      var detail = new Extension(PAS + "extension-documentInformation");
      detail.addExtension(
          "reportTypeCode",
          new CodeableConcept(new Coding("https://codesystem.x12.org/005010/755", "OZ", null)));
      info.addExtension(detail);
    }
    if (input.last() && !received) {
      if (!pended) {
        throw conflict();
      }
      updated.getMeta().addTag(CdexRequestService.DELIVERED_SYSTEM, RECEIVED, null);
    } else if (transaction.getEntry().isEmpty()) {
      return;
    }
    transaction
        .addEntry()
        .setFullUrl(fhir.getServerBase() + "/" + ClaimSubmitService.referenceOf(claim))
        .setResource(updated)
        .getRequest()
        .setMethod(Bundle.HTTPVerb.PUT)
        .setUrl(ClaimSubmitService.referenceOf(claim))
        .setIfMatch("W/\"" + version + "\"");
    fhir.transaction().withBundle(transaction).execute();
  }

  private static String documentId(String authorization, Attachment data) {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      digest.update(
          (authorization + "\n" + data.getTitle() + "\n").getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest.digest(data.getData()));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException(ex);
    }
  }

  private static boolean localPatient(Claim claim) {
    var reference = claim.getPatient().getReferenceElement();
    return !reference.isAbsolute()
        && "Patient".equals(reference.getResourceType())
        && reference.hasIdPart();
  }

  private static boolean sameIdentifier(Identifier expected, Identifier actual) {
    return expected.hasSystem()
        && expected.hasValue()
        && expected.getSystem().equals(actual.getSystem())
        && expected.getValue().equals(actual.getValue());
  }

  private static Identifier identifier(
      List<ParametersParameterComponent> parts, String name, String system) {
    if (!(one(parts, name).getValue() instanceof Identifier identifier)
        || !system.equals(identifier.getSystem())
        || !identifier.hasValue()
        || identifier.getValue().length() > 100) {
      throw invalid();
    }
    return identifier;
  }

  private static ParametersParameterComponent one(
      List<ParametersParameterComponent> parts, String name) {
    var matches = parts.stream().filter(part -> name.equals(part.getName())).toList();
    if (matches.size() != 1) {
      throw invalid();
    }
    return matches.getFirst();
  }

  private static InvalidRequestException invalid() {
    return new InvalidRequestException(
        "The submitted documents do not match the CDex attachment contract");
  }

  private static ResourceVersionConflictException conflict() {
    return new ResourceVersionConflictException(
        "The authorization cannot accept additional documents");
  }

  private record Submission(
      String authorization,
      Identifier member,
      Identifier clinic,
      boolean last,
      List<DocumentReference> documents) {}
}
