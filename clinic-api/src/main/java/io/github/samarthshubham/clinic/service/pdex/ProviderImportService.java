package io.github.samarthshubham.clinic.service.pdex;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.DataFormatException;
import ca.uhn.fhir.parser.IParser;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import io.github.samarthshubham.clinic.client.ProviderExportClient;
import io.github.samarthshubham.clinic.client.ProviderExportClient.ExportFile;
import io.github.samarthshubham.clinic.config.PayerApiProperties;
import io.github.samarthshubham.clinic.dto.ProviderImportResult;
import io.github.samarthshubham.clinic.exception.ProviderImportUnavailableException;
import io.github.samarthshubham.clinic.mapper.CoverageMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.DomainResource;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.ExplanationOfBenefit;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.MedicationDispense;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.stereotype.Service;

@Service
public class ProviderImportService {
  static final String REVISION_SYSTEM =
      "http://praxis.clinic/fhir/CodeSystem/payer-import-revision";
  private static final String SOURCE_TIME_SYSTEM =
      "http://praxis.clinic/fhir/CodeSystem/payer-import-source-time";
  private static final int MAX_ROWS = 2000;
  private static final String ID = "[A-Za-z0-9.-]{1,64}";
  private final ProviderExportClient export;
  private final IGenericClient fhir;
  private final FhirContext context;
  private final String payerId;
  private final String payerFhir;

  public ProviderImportService(
      ProviderExportClient export,
      IGenericClient fhir,
      FhirContext context,
      PayerApiProperties payer) {
    this.export = export;
    this.fhir = fhir;
    this.context = context;
    payerId = payer.payerId();
    payerFhir = payer.baseUrl().replaceFirst("/$", "") + "/fhir/";
  }

  public String start() {
    return export.start();
  }

  public ProviderImportResult poll(String job, String actor) {
    var poll = export.poll(job);
    if (poll.retryAfterSeconds() != null) {
      return new ProviderImportResult(poll.retryAfterSeconds(), 0, 0, 0);
    }
    return importFiles(export.download(poll.files()), actor);
  }

  synchronized ProviderImportResult importFiles(List<ExportFile> files, String actor) {
    IParser parser = context.newJsonParser();
    Map<String, DomainResource> rows = readRows(files, parser);
    try {
      Map<String, LocalMember> members = new HashMap<>();
      rows.forEach(
          (key, row) -> {
            if (row instanceof Patient patient) {
              LocalMember member = match(patient);
              if (member != null) {
                members.put(key, member);
              }
            }
          });

      Map<String, String> references = localReferences(rows, members);
      Bundle transaction = new Bundle().setType(Bundle.BundleType.TRANSACTION);
      int imported = 0;
      int unchanged = 0;
      int unmatched = 0;
      for (var entry : rows.entrySet()) {
        DomainResource row = entry.getValue();
        if (row instanceof Patient || row instanceof Coverage) {
          continue;
        }
        String target = references.get(entry.getKey());
        if (target == null) {
          unmatched++;
        } else if (append(transaction, parser, row, entry.getKey(), target, references, actor)) {
          imported++;
        } else {
          unchanged++;
        }
      }
      if (transaction.hasEntry()) {
        Bundle result = fhir.transaction().withBundle(transaction).execute();
        if (result.getEntry().size() != transaction.getEntry().size()
            || result.getEntry().stream()
                .anyMatch(
                    entry ->
                        !entry.getResponse().hasStatus()
                            || !entry.getResponse().getStatus().matches("2[0-9]{2}( .*)?"))) {
          throw storageFailure();
        }
      }
      return new ProviderImportResult(null, imported, unchanged, unmatched);
    } catch (BaseServerResponseException e) {
      throw storageFailure();
    }
  }

  private Map<String, DomainResource> readRows(List<ExportFile> files, IParser parser) {
    Map<String, DomainResource> rows = new LinkedHashMap<>();
    try {
      for (ExportFile file : files) {
        for (String line : file.ndjson().lines().toList()) {
          if (line.isBlank()) {
            continue;
          }
          if (!(parser.parseResource(line) instanceof DomainResource row)
              || !file.type().equals(row.fhirType())
              || !row.getIdElement().hasIdPart()
              || !row.getIdElement().getIdPart().matches(ID)
              || rows.size() >= MAX_ROWS) {
            throw invalidExport();
          }
          String key = row.fhirType() + "/" + row.getIdElement().getIdPart();
          if (rows.putIfAbsent(key, row) != null) {
            throw invalidExport();
          }
        }
      }
      return rows;
    } catch (DataFormatException ex) {
      throw invalidExport();
    }
  }

  private LocalMember match(Patient payerPatient) {
    String memberId = memberId(payerPatient.getIdentifier());
    String birthDate = payerPatient.getBirthDateElement().getValueAsString();
    if (memberId == null || birthDate == null || !birthDate.matches("\\d{4}-\\d{2}-\\d{2}")) {
      return null;
    }
    Bundle result =
        fhir.search()
            .forResource(Coverage.class)
            .where(
                Coverage.IDENTIFIER
                    .exactly()
                    .systemAndCode(CoverageMapper.MEMBER_ID_SYSTEM, memberId))
            .count(100)
            .returnBundle(Bundle.class)
            .execute();
    if (result.getLink(Bundle.LINK_NEXT) != null) {
      return null;
    }
    var coverages =
        result.getEntry().stream()
            .map(Bundle.BundleEntryComponent::getResource)
            .filter(Coverage.class::isInstance)
            .map(Coverage.class::cast)
            .filter(coverage -> CoverageMapper.isForPayer(coverage, payerId))
            .filter(coverage -> memberId.equals(memberId(coverage.getIdentifier())))
            .filter(coverage -> coverage.getStatus() != Coverage.CoverageStatus.ENTEREDINERROR)
            .filter(coverage -> isPatient(coverage.getBeneficiary().getReference()))
            .toList();
    var beneficiaries =
        coverages.stream().map(c -> c.getBeneficiary().getReference()).distinct().toList();
    if (beneficiaries.size() != 1) {
      return null;
    }
    String subject = beneficiaries.getFirst();
    Patient clinicPatient = (Patient) read(subject);
    if (clinicPatient == null
        || !birthDate.equals(clinicPatient.getBirthDateElement().getValueAsString())) {
      return null;
    }
    String localCoverage =
        coverages.size() == 1
            ? "Coverage/" + coverages.getFirst().getIdElement().getIdPart()
            : null;
    return new LocalMember(subject, memberId, localCoverage);
  }

  private Map<String, String> localReferences(
      Map<String, DomainResource> rows, Map<String, LocalMember> members) {
    Map<String, String> references = new HashMap<>();
    members.forEach((key, member) -> references.put(key, member.patient()));
    rows.forEach(
        (key, row) -> {
          if (row instanceof Patient) {
            return;
          }
          String subject = subject(row);
          if (!isPatient(subject)) {
            throw invalidExport();
          }
          LocalMember member = members.get(subject);
          if (member == null) {
            return;
          }
          if (row instanceof Coverage coverage) {
            if (member.coverage() != null
                && member.memberId().equals(memberId(coverage.getIdentifier()))) {
              references.put(key, member.coverage());
            }
          } else {
            references.put(key, row.fhirType() + "/payer-" + stableId(payerId + "|" + key));
          }
        });
    return references;
  }

  private static boolean sameSource(Resource existing, String source) {
    String recorded = existing.getMeta().getSource();
    if (recorded == null) {
      return false;
    }
    // HAPI appends the request ID as a fragment in Meta.source.
    String identity = recorded.split("#", 2)[0];
    return identity.equals(source) || identity.startsWith(source + "/_history/");
  }

  private boolean append(
      Bundle transaction,
      IParser parser,
      DomainResource row,
      String key,
      String target,
      Map<String, String> references,
      String actor) {
    String sourceVersion = row.getMeta().getVersionId();
    Instant sourceUpdated =
        row.getMeta().hasLastUpdated() ? row.getMeta().getLastUpdated().toInstant() : null;
    String source = payerFhir + key;
    if (sourceVersion != null && sourceVersion.matches(ID)) {
      source += "/_history/" + sourceVersion;
    }
    Resource existing = read(target);
    if (existing != null && !sameSource(existing, payerFhir + key)) {
      throw invalidExport();
    }
    if (sourceUpdated != null
        && existing != null
        && existing.getMeta().getTag().stream()
            .anyMatch(
                tag ->
                    SOURCE_TIME_SYSTEM.equals(tag.getSystem())
                        && Instant.parse(tag.getCode()).isAfter(sourceUpdated))) {
      return false;
    }
    row.setId(target);
    row.setText(null);
    row.getMeta().setVersionId(null).setLastUpdated(null).setSource(source);
    row.getMeta()
        .getTag()
        .removeIf(
            tag ->
                REVISION_SYSTEM.equals(tag.getSystem())
                    || SOURCE_TIME_SYSTEM.equals(tag.getSystem()));
    if (sourceUpdated != null) {
      row.getMeta().addTag(SOURCE_TIME_SYSTEM, sourceUpdated.toString(), null);
    }
    for (Reference reference :
        context.newTerser().getAllPopulatedChildElementsOfType(row, Reference.class)) {
      String ref = reference.getReference();
      if (ref != null && ref.matches("[A-Z][A-Za-z]+/" + ID + "(/_history/" + ID + ")?")) {
        String versionless = ref.split("/_history/", 2)[0];
        reference.setReference(references.getOrDefault(versionless, payerFhir + ref));
      }
    }
    String revision = contentDigest(parser.encodeResourceToString(row));
    if (existing != null && existing.getMeta().getTag(REVISION_SYSTEM, revision) != null) {
      return false;
    }
    row.getMeta().addTag(REVISION_SYSTEM, revision, null);
    addPut(transaction, target, row);
    String provenanceId = "Provenance/payer-" + stableId(target + "|" + revision);
    if (read(provenanceId) == null) {
      var provenance =
          new Provenance()
              .setRecorded(Date.from(Instant.now()))
              .setActivity(new CodeableConcept().setText("Provider Access import"))
              .addTarget(new Reference(target));
      provenance
          .addAgent()
          .setWho(
              new Reference()
                  .setIdentifier(
                      new Identifier()
                          .setSystem("http://praxis.clinic/fhir/identifier/clinic-user")
                          .setValue(actor)));
      provenance
          .addEntity()
          .setRole(Provenance.ProvenanceEntityRole.SOURCE)
          .setWhat(new Reference(source));
      provenance.setId(provenanceId);
      addPut(transaction, provenanceId, provenance);
    }
    return true;
  }

  private void addPut(Bundle transaction, String target, Resource resource) {
    transaction
        .addEntry()
        .setFullUrl(fhir.getServerBase() + "/" + target)
        .setResource(resource)
        .getRequest()
        .setMethod(Bundle.HTTPVerb.PUT)
        .setUrl(target);
  }

  private Resource read(String reference) {
    String[] parts = reference.split("/", 2);
    try {
      return (Resource) fhir.read().resource(parts[0]).withId(parts[1]).execute();
    } catch (ResourceNotFoundException e) {
      return null;
    }
  }

  private static String subject(DomainResource row) {
    return switch (row) {
      case Condition resource -> resource.getSubject().getReference();
      case Coverage resource -> resource.getBeneficiary().getReference();
      case Encounter resource -> resource.getSubject().getReference();
      case ExplanationOfBenefit resource -> resource.getPatient().getReference();
      case MedicationDispense resource -> resource.getSubject().getReference();
      case Observation resource -> resource.getSubject().getReference();
      default -> throw invalidExport();
    };
  }

  private static boolean isPatient(String reference) {
    return reference != null && reference.matches("Patient/" + ID);
  }

  private static String memberId(List<Identifier> identifiers) {
    var ids =
        identifiers.stream()
            .filter(id -> CoverageMapper.MEMBER_ID_SYSTEM.equals(id.getSystem()))
            .filter(Identifier::hasValue)
            .map(Identifier::getValue)
            .distinct()
            .toList();
    return ids.size() == 1 ? ids.getFirst() : null;
  }

  private static String stableId(String key) {
    return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
  }

  private static String contentDigest(String json) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(json.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static ProviderImportUnavailableException storageFailure() {
    return new ProviderImportUnavailableException(
        "The clinic could not save the payer records. Try again later.");
  }

  private static ProviderImportUnavailableException invalidExport() {
    return new ProviderImportUnavailableException("The payer returned invalid import data.");
  }

  private record LocalMember(String patient, String memberId, String coverage) {}
}
