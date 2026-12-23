package io.github.samarthshubham.clinic.service.dtr;

import ca.uhn.fhir.context.FhirContext;
import io.github.samarthshubham.clinic.client.DtrPackage;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.hl7.fhir.r4.model.Base;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.DataRequirement;
import org.hl7.fhir.r4.model.Expression;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Library;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.opencds.cqf.fhir.cql.EvaluationSettings;
import org.opencds.cqf.fhir.cr.cpg.r4.R4LibraryEvaluationService;
import org.opencds.cqf.fhir.utility.repository.InMemoryFhirRepository;
import org.springframework.stereotype.Component;

@Component
class DtrCqlEvaluator {

  static final String CQL = "text/cql";
  static final String CQL_IDENTIFIER = "text/cql-identifier";
  static final String CQF_LIBRARY = "http://hl7.org/fhir/StructureDefinition/cqf-library";
  private static final Pattern QUALIFIED_IDENTIFIER =
      Pattern.compile("^(?:\"([^\"]+)\"|([A-Za-z_][A-Za-z0-9_]*))\\.(.+)$");

  private final FhirContext fhirContext;

  DtrCqlEvaluator(FhirContext fhirContext) {
    this.fhirContext = fhirContext;
  }

  static boolean isCql(Expression expression) {
    return CQL.equals(expression.getLanguage()) || CQL_IDENTIFIER.equals(expression.getLanguage());
  }

  List<Base> evaluate(
      DtrPackage questionnairePackage, Expression expression, Map<String, List<Base>> scope) {
    Patient patient =
        scope.getOrDefault("patient", List.of()).stream()
            .filter(Patient.class::isInstance)
            .map(Patient.class::cast)
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("CQL needs a launch patient"));
    String identifier = expression.getExpression().trim();
    Matcher qualified = QUALIFIED_IDENTIFIER.matcher(identifier);
    String libraryName = null;
    String statement = identifier;
    if (qualified.matches()) {
      libraryName = qualified.group(1) != null ? qualified.group(1) : qualified.group(2);
      statement = qualified.group(3);
    }
    statement = unquote(statement);

    Library selected = referencedLibrary(questionnairePackage, libraryName);
    if (selected.getDataRequirement().stream()
        .map(DataRequirement::getType)
        .anyMatch(type -> !"Condition".equals(type))) {
      throw new IllegalArgumentException("Unsupported CQL data requirement");
    }

    Parameters result =
        new R4LibraryEvaluationService(
                repository(questionnairePackage, selected), EvaluationSettings.getDefault())
            .evaluate(
                new IdType("Library", selected.getIdElement().getIdPart()),
                "Patient/" + patient.getIdPart(),
                List.of(statement),
                null,
                patientData(patient, scope),
                null,
                null,
                null,
                null);
    if (result.getParameter().stream()
        .anyMatch(parameter -> parameter.getResource() instanceof OperationOutcome)) {
      throw new IllegalArgumentException("CQL library evaluation failed");
    }
    String name = statement;
    return result.getParameter().stream()
        .filter(parameter -> name.equals(parameter.getName()))
        .map(parameter -> parameter.hasValue() ? parameter.getValue() : parameter.getResource())
        .filter(Objects::nonNull)
        .map(Base.class::cast)
        .toList();
  }

  private static Library referencedLibrary(DtrPackage questionnairePackage, String libraryName) {
    List<String> references =
        questionnairePackage.questionnaire().getExtensionsByUrl(CQF_LIBRARY).stream()
            .map(Extension::getValue)
            .filter(CanonicalType.class::isInstance)
            .map(CanonicalType.class::cast)
            .map(CanonicalType::getValue)
            .toList();
    List<Library> candidates =
        questionnairePackage.libraries().stream()
            .filter(library -> libraryName == null || libraryName.equals(library.getName()))
            .filter(
                library ->
                    references.contains(library.getUrl())
                        || references.contains(library.getUrl() + "|" + library.getVersion()))
            .toList();
    if (candidates.size() != 1) {
      throw new IllegalArgumentException("CQL identifier requires one referenced package library");
    }
    return candidates.getFirst();
  }

  private InMemoryFhirRepository repository(DtrPackage questionnairePackage, Library selected) {
    InMemoryFhirRepository repository = new InMemoryFhirRepository(fhirContext);
    questionnairePackage.valueSets().forEach(valueSet -> repository.update(valueSet, null));
    questionnairePackage
        .libraries()
        .forEach(
            library -> {
              Library copy = library.copy();
              copy.setId(new IdType("Library", library.getIdElement().getIdPart()));
              if (library == selected) {
                // The engine takes the last URL segment as the CQL library name; Library.name holds
                // the real one, so the evaluated library is looked up by id instead.
                copy.setUrl(null);
              }
              repository.update(copy, null);
            });
    return repository;
  }

  private static Bundle patientData(Patient patient, Map<String, List<Base>> scope) {
    Map<String, Condition> conditions = new LinkedHashMap<>();
    scope.values().stream()
        .flatMap(List::stream)
        .filter(Bundle.class::isInstance)
        .map(Bundle.class::cast)
        .flatMap(bundle -> bundle.getEntry().stream())
        .map(Bundle.BundleEntryComponent::getResource)
        .filter(Condition.class::isInstance)
        .map(Condition.class::cast)
        .filter(condition -> belongsTo(condition, patient))
        .forEach(
            condition -> conditions.putIfAbsent(condition.getIdElement().getIdPart(), condition));
    Bundle data = new Bundle().setType(Bundle.BundleType.COLLECTION);
    data.addEntry().setResource(patient);
    conditions.values().forEach(condition -> data.addEntry().setResource(condition));
    return data;
  }

  private static boolean belongsTo(Condition condition, Patient patient) {
    IdType subject = new IdType(condition.getSubject().getReference());
    return "Patient".equals(subject.getResourceType())
        && patient.getIdPart().equals(subject.getIdPart());
  }

  private static String unquote(String identifier) {
    return identifier.length() > 1 && identifier.startsWith("\"") && identifier.endsWith("\"")
        ? identifier.substring(1, identifier.length() - 1)
        : identifier;
  }
}
