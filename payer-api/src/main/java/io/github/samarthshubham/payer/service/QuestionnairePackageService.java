package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.model.api.TemporalPrecisionEnum;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TimeZone;
import java.util.UUID;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DeviceRequest;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.Library;
import org.hl7.fhir.r4.model.MedicationRequest;
import org.hl7.fhir.r4.model.MetadataResource;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.hl7.fhir.r4.model.UrlType;
import org.hl7.fhir.r4.model.ValueSet;
import org.springframework.stereotype.Service;

@Service
public class QuestionnairePackageService {

  public static final String PAYER_BASE = "http://praxishealthplan.example/fhir";
  static final String PACKAGE_BUNDLE_PROFILE =
      "http://hl7.org/fhir/us/davinci-dtr/StructureDefinition/DTR-QPackageBundle";
  static final String OUTPUT_PROFILE =
      "http://hl7.org/fhir/us/davinci-dtr/StructureDefinition/dtr-qpackage-output-parameters";
  static final String RESPONSE_PROFILE =
      "http://hl7.org/fhir/us/davinci-dtr/StructureDefinition/dtr-questionnaireresponse";
  static final String QR_COVERAGE =
      "http://hl7.org/fhir/us/davinci-dtr/StructureDefinition/qr-coverage";
  static final String QR_CONTEXT =
      "http://hl7.org/fhir/us/davinci-dtr/StructureDefinition/qr-context";
  static final String INTENDED_USE =
      "http://hl7.org/fhir/us/davinci-dtr/StructureDefinition/intendedUse";
  static final String COVERAGE_INFORMATION_CODES =
      "http://hl7.org/fhir/us/davinci-crd/CodeSystem/coverage-information-codes";
  static final String CQF_LIBRARY = "http://hl7.org/fhir/StructureDefinition/cqf-library";
  static final String TERMINOLOGY_SERVER =
      "http://hl7.org/fhir/StructureDefinition/preferredTerminologyServer";
  static final String UNIT_VALUE_SET =
      "http://hl7.org/fhir/StructureDefinition/questionnaire-unitValueSet";

  private final CanonicalResources canonicalResources;
  private final ValueSetExpansionService expansions;
  private final CoverageRuleService coverageRules;
  private final MemberCoverageService memberCoverages;
  private final CoverageAssertionService coverageAssertions;
  private final Clock clock;

  public QuestionnairePackageService(
      CanonicalResources canonicalResources,
      ValueSetExpansionService expansions,
      CoverageRuleService coverageRules,
      MemberCoverageService memberCoverages,
      CoverageAssertionService coverageAssertions,
      Clock clock) {
    this.canonicalResources = canonicalResources;
    this.expansions = expansions;
    this.coverageRules = coverageRules;
    this.memberCoverages = memberCoverages;
    this.coverageAssertions = coverageAssertions;
    this.clock = clock;
  }

  public Parameters questionnairePackages(
      Coverage coverage,
      List<Resource> orders,
      List<String> questionnaires,
      String context,
      Date changedSince,
      String fhirBase) {
    String memberId = MemberCoverageService.memberId(coverage);
    if (memberCoverages.check(memberId, LocalDate.now(clock)).status()
        == MemberCoverageCheck.Status.NO_MEMBER_FOUND) {
      throw sourceDataError("Praxis Health Plan has no member with this coverage's member id");
    }
    Map<String, List<Resource>> ordersByCanonical = new LinkedHashMap<>();
    questionnaires.forEach(canonical -> ordersByCanonical.put(canonical, new ArrayList<>()));
    if (context != null) {
      List<String> asserted = coverageAssertions.questionnaires(context, memberId);
      if (asserted.isEmpty()) {
        throw sourceDataError(
            "Praxis Health Plan has no coverage assertion " + context + " for this member");
      }
      asserted.forEach(canonical -> ordersByCanonical.putIfAbsent(canonical, new ArrayList<>()));
    }
    for (Resource order : orders) {
      String canonical = questionnaireFor(order);
      if (canonical != null) {
        ordersByCanonical.computeIfAbsent(canonical, k -> new ArrayList<>()).add(order);
      }
    }

    Parameters output = new Parameters();
    output.getMeta().addProfile(OUTPUT_PROFILE);
    OperationOutcome outcome = new OperationOutcome();
    if (ordersByCanonical.isEmpty()) {
      addIssue(
          outcome,
          OperationOutcome.IssueSeverity.INFORMATION,
          OperationOutcome.IssueType.INFORMATIONAL,
          "Praxis Health Plan needs no documentation for these orders");
    }

    List<Questionnaire> found =
        canonicalResources.search(Questionnaire.class, ordersByCanonical.keySet());
    Map<Questionnaire, List<Resource>> packages = new LinkedHashMap<>();
    ordersByCanonical.forEach(
        (canonical, canonicalOrders) -> {
          Questionnaire questionnaire = CanonicalResources.matching(found, canonical);
          if (questionnaire == null) {
            addIssue(
                outcome,
                OperationOutcome.IssueSeverity.WARNING,
                OperationOutcome.IssueType.NOTFOUND,
                "Praxis Health Plan has no Questionnaire " + canonical);
          } else {
            packages.computeIfAbsent(questionnaire, k -> new ArrayList<>()).addAll(canonicalOrders);
          }
        });

    List<Questionnaire> questionSets =
        canonicalResources.search(
            Questionnaire.class,
            packages.keySet().stream()
                .filter(AdaptiveForm::isAdaptive)
                .map(AdaptiveForm::questionSet)
                .toList());
    Map<Questionnaire, Questionnaire> definitions = new LinkedHashMap<>();
    packages
        .keySet()
        .forEach(
            questionnaire -> {
              if (AdaptiveForm.isAdaptive(questionnaire)) {
                resolve(questionSets, List.of(AdaptiveForm.questionSet(questionnaire)), outcome)
                    .forEach(questionSet -> definitions.put(questionnaire, questionSet));
              } else {
                definitions.put(questionnaire, questionnaire);
              }
            });
    packages.keySet().retainAll(definitions.keySet());

    List<Library> libraries =
        canonicalResources.search(
            Library.class,
            definitions.entrySet().stream()
                .flatMap(entry -> libraryUrls(entry.getKey(), entry.getValue()))
                .toList());
    List<ValueSet> valueSets =
        canonicalResources.search(
            ValueSet.class,
            definitions.values().stream().flatMap(q -> valueSetUrls(q.getItem())).toList());

    packages.forEach(
        (questionnaire, packageOrders) -> {
          Questionnaire definition = definitions.get(questionnaire);
          List<Library> packageLibraries =
              resolve(libraries, libraryUrls(questionnaire, definition).toList(), outcome);
          List<ValueSet> packageValueSets =
              resolve(valueSets, valueSetUrls(definition.getItem()).toList(), outcome);
          if (changedSince == null
              || changedSince(
                  changedSince,
                  List.of(questionnaire, definition),
                  packageLibraries,
                  packageValueSets)) {
            output
                .addParameter()
                .setName("packagebundle")
                .setResource(
                    packageBundle(
                        published(questionnaire, fhirBase),
                        coverage,
                        packageOrders,
                        packageLibraries,
                        packageValueSets));
          }
        });

    if (outcome.hasIssue()) {
      output.addParameter().setName("outcome").setResource(outcome);
    }
    return output;
  }

  private String questionnaireFor(Resource order) {
    for (Coding coding : codings(order)) {
      if (coding.hasSystem() && coding.hasCode()) {
        CoverageRule rule = coverageRules.findRule(coding.getSystem(), coding.getCode());
        if (rule.docNeeded()) {
          return rule.questionnaire();
        }
      }
    }
    return null;
  }

  private static List<Coding> codings(Resource order) {
    CodeableConcept code =
        switch (order) {
          case ServiceRequest request -> request.getCode();
          case DeviceRequest request ->
              request.hasCodeCodeableConcept() ? request.getCodeCodeableConcept() : null;
          case MedicationRequest request ->
              request.hasMedicationCodeableConcept()
                  ? request.getMedicationCodeableConcept()
                  : null;
          default -> null;
        };
    return code == null ? List.of() : code.getCoding();
  }

  private static <T extends MetadataResource> List<T> resolve(
      List<T> resources, List<String> canonicals, OperationOutcome outcome) {
    List<T> resolved = new ArrayList<>();
    for (String canonical : new LinkedHashSet<>(canonicals)) {
      T resource = CanonicalResources.matching(resources, canonical);
      if (resource == null) {
        addIssue(
            outcome,
            OperationOutcome.IssueSeverity.WARNING,
            OperationOutcome.IssueType.NOTFOUND,
            "Praxis Health Plan has no " + canonical + " for the package");
      } else if (!resolved.contains(resource)) {
        resolved.add(resource);
      }
    }
    return resolved;
  }

  /**
   * The form's Libraries: an adaptive form's own and those of the question set it is built from.
   */
  private static Stream<String> libraryUrls(Questionnaire questionnaire, Questionnaire definition) {
    return Stream.of(questionnaire, definition)
        .distinct()
        .flatMap(form -> form.getExtensionsByUrl(CQF_LIBRARY).stream())
        .map(extension -> ((CanonicalType) extension.getValue()).getValue())
        .filter(Objects::nonNull);
  }

  private static Stream<String> valueSetUrls(List<Questionnaire.QuestionnaireItemComponent> items) {
    return items.stream()
        .flatMap(
            item ->
                Stream.of(
                        Stream.of(item.getAnswerValueSet()),
                        item.getExtensionsByUrl(UNIT_VALUE_SET).stream()
                            .map(extension -> extension.getValue().primitiveValue()),
                        valueSetUrls(item.getItem()))
                    .flatMap(urls -> urls))
        .filter(url -> url != null && !url.startsWith("#"));
  }

  /**
   * The Questionnaire as this server publishes it: its adaptive endpoint and preferred terminology
   * server point at this server's FHIR base.
   */
  private static Questionnaire published(Questionnaire questionnaire, String fhirBase) {
    Questionnaire published = AdaptiveForm.withEndpoint(questionnaire, fhirBase);
    Extension server = published.getExtensionByUrl(TERMINOLOGY_SERVER);
    if (fhirBase == null
        || server == null
        || !PAYER_BASE.equals(server.getValue().primitiveValue())) {
      return published;
    }
    published = published == questionnaire ? questionnaire.copy() : published;
    published.getExtensionByUrl(TERMINOLOGY_SERVER).setValue(new UrlType(fhirBase));
    return published;
  }

  private static boolean changedSince(
      Date since,
      List<Questionnaire> questionnaires,
      List<Library> libraries,
      List<ValueSet> valueSets) {
    return Stream.of(questionnaires, libraries, valueSets)
        .flatMap(List::stream)
        .map(resource -> resource.getMeta().getLastUpdated())
        .anyMatch(lastUpdated -> lastUpdated == null || lastUpdated.after(since));
  }

  private Bundle packageBundle(
      Questionnaire questionnaire,
      Coverage coverage,
      List<Resource> orders,
      List<Library> libraries,
      List<ValueSet> valueSets) {
    Bundle bundle = new Bundle().setType(Bundle.BundleType.COLLECTION);
    bundle.getMeta().addProfile(PACKAGE_BUNDLE_PROFILE);
    addEntry(bundle, questionnaire);
    QuestionnaireResponse response = emptyResponse(questionnaire, coverage, orders);
    bundle
        .addEntry()
        .setFullUrl("urn:uuid:" + response.getIdElement().getIdPart())
        .setResource(response);
    libraries.forEach(library -> addEntry(bundle, library));
    valueSets.forEach(valueSet -> addEntry(bundle, expansions.withCurrentExpansion(valueSet)));
    return bundle;
  }

  private static UnprocessableEntityException sourceDataError(String diagnostics) {
    OperationOutcome outcome = new OperationOutcome();
    addIssue(
        outcome,
        OperationOutcome.IssueSeverity.ERROR,
        OperationOutcome.IssueType.NOTFOUND,
        diagnostics);
    return new UnprocessableEntityException(diagnostics, outcome);
  }

  private static void addEntry(Bundle bundle, MetadataResource resource) {
    MetadataResource copy = resource.copy();
    copy.setId(resource.getIdElement().getIdPart());
    copy.getMeta().setVersionId(null).setLastUpdated(null).setSource(null);
    bundle
        .addEntry()
        .setFullUrl(PAYER_BASE + "/" + copy.fhirType() + "/" + copy.getIdPart())
        .setResource(copy);
  }

  private QuestionnaireResponse emptyResponse(
      Questionnaire questionnaire, Coverage coverage, List<Resource> orders) {
    QuestionnaireResponse response = new QuestionnaireResponse();
    List<String> orderReferences =
        orders.stream()
            .filter(Resource::hasIdElement)
            .map(order -> order.fhirType() + "/" + order.getIdElement().getIdPart())
            .toList();
    String coverageReference = "Coverage/" + coverage.getIdElement().getIdPart();
    String packageKey =
        String.join(
            "|", questionnaire.getUrl(), coverageReference, String.join(",", orderReferences));
    response.setId(UUID.nameUUIDFromBytes(packageKey.getBytes(StandardCharsets.UTF_8)).toString());
    response.getMeta().addProfile(RESPONSE_PROFILE);
    response.addExtension(QR_COVERAGE, new Reference(coverageReference));
    response.addExtension(
        INTENDED_USE,
        new CodeableConcept(
            new Coding(COVERAGE_INFORMATION_CODES, "withpa", "Include in prior authorization")));
    orderReferences.forEach(
        reference -> response.addExtension(QR_CONTEXT, new Reference(reference)));
    if (AdaptiveForm.isAdaptive(questionnaire)) {
      AdaptiveForm.containEmptyForm(response, questionnaire);
    } else {
      response.setQuestionnaire(CanonicalResources.canonical(questionnaire));
    }
    response.setStatus(QuestionnaireResponse.QuestionnaireResponseStatus.INPROGRESS);
    response.setAuthoredElement(
        new DateTimeType(
            Date.from(clock.instant()), TemporalPrecisionEnum.SECOND, TimeZone.getTimeZone("UTC")));
    response.setSubject(new Reference(coverage.getBeneficiary().getReference()));
    return response;
  }

  private static void addIssue(
      OperationOutcome outcome,
      OperationOutcome.IssueSeverity severity,
      OperationOutcome.IssueType type,
      String diagnostics) {
    outcome.addIssue().setSeverity(severity).setCode(type).setDiagnostics(diagnostics);
  }
}
