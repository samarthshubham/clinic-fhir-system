package io.github.samarthshubham.clinic.service.dtr;

import ca.uhn.fhir.context.FhirContext;
import io.github.samarthshubham.clinic.client.DtrPackage;
import java.util.List;
import java.util.Map;
import org.hl7.fhir.r4.model.Base;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.Expression;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Library;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.opencds.cqf.fhir.cql.EvaluationSettings;
import org.opencds.cqf.fhir.cr.cpg.r4.R4LibraryEvaluationService;
import org.opencds.cqf.fhir.utility.repository.InMemoryFhirRepository;
import org.springframework.stereotype.Component;

@Component
class DtrCqlEvaluator {

  static final String CQL_IDENTIFIER = "text/cql-identifier";
  private static final String CQF_LIBRARY = "http://hl7.org/fhir/StructureDefinition/cqf-library";

  private final FhirContext fhirContext;

  DtrCqlEvaluator(FhirContext fhirContext) {
    this.fhirContext = fhirContext;
  }

  List<Base> evaluate(
      DtrPackage questionnairePackage, Expression expression, Map<String, List<Base>> scope) {
    Patient patient =
        scope.getOrDefault("patient", List.of()).stream()
            .filter(Patient.class::isInstance)
            .map(Patient.class::cast)
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("CQL needs a launch patient"));
    List<Library> libraries = questionnairePackage.libraries();
    String identifier = expression.getExpression();
    int separator = identifier.indexOf('.');
    String name = separator < 0 ? null : identifier.substring(0, separator).replace("\"", "");
    String statement = identifier.substring(separator + 1);
    List<String> references =
        questionnairePackage.questionnaire().getExtensionsByUrl(CQF_LIBRARY).stream()
            .map(Extension::getValue)
            .filter(CanonicalType.class::isInstance)
            .map(CanonicalType.class::cast)
            .map(CanonicalType::getValue)
            .toList();
    List<Library> candidates =
        libraries.stream()
            .filter(library -> name == null || name.equals(library.getName()))
            .filter(
                library ->
                    references.contains(library.getUrl())
                        || references.contains(library.getUrl() + "|" + library.getVersion()))
            .toList();
    if (candidates.size() != 1) {
      throw new IllegalArgumentException("CQL identifier requires one referenced package library");
    }

    Library selected = candidates.getFirst();
    InMemoryFhirRepository repository = new InMemoryFhirRepository(fhirContext);
    questionnairePackage.valueSets().forEach(valueSet -> repository.update(valueSet, null));
    libraries.forEach(
        library -> {
          Library copy = library.copy();
          copy.setId(new IdType("Library", library.getIdElement().getIdPart()));
          if (library == selected) {
            // CQF resolves a library URL's tail as the CQL name, which may differ from
            // Library.name.
            copy.setUrl(null);
          }
          repository.update(copy, null);
        });

    Bundle patientData = new Bundle().setType(Bundle.BundleType.COLLECTION);
    patientData.addEntry().setResource(patient);
    if (selected.getDataRequirement().stream()
        .anyMatch(requirement -> !"Condition".equals(requirement.getType()))) {
      throw new IllegalArgumentException("Unsupported CQL data requirement");
    }
    scope.getOrDefault("conditions", List.of()).stream()
        .filter(Bundle.class::isInstance)
        .map(Bundle.class::cast)
        .flatMap(bundle -> bundle.getEntry().stream())
        .map(Bundle.BundleEntryComponent::getResource)
        .filter(Condition.class::isInstance)
        .map(Condition.class::cast)
        .filter(condition -> belongsTo(condition, patient))
        .forEach(condition -> patientData.addEntry().setResource(condition));

    Parameters result =
        new R4LibraryEvaluationService(repository, EvaluationSettings.getDefault())
            .evaluate(
                new IdType("Library", selected.getIdElement().getIdPart()),
                "Patient/" + patient.getIdPart(),
                List.of(statement),
                null,
                patientData,
                null,
                null,
                null,
                null);
    if (result.getParameter().stream().anyMatch(parameter -> parameter.hasResource())) {
      throw new IllegalArgumentException("CQL library evaluation failed");
    }
    return result.getParameter().stream()
        .filter(parameter -> statement.equals(parameter.getName()) && parameter.hasValue())
        .map(parameter -> (Base) parameter.getValue())
        .toList();
  }

  private static boolean belongsTo(Condition condition, Patient patient) {
    var subject = condition.getSubject().getReferenceElement();
    return "Patient".equals(subject.getResourceType())
        && patient.getIdPart().equals(subject.getIdPart());
  }
}
