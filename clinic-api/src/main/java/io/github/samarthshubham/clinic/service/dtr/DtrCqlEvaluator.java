package io.github.samarthshubham.clinic.service.dtr;

import ca.uhn.fhir.context.FhirContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.samarthshubham.clinic.client.DtrPackage;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.hl7.fhir.r4.model.Attachment;
import org.hl7.fhir.r4.model.Base;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.DataRequirement;
import org.hl7.fhir.r4.model.Expression;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Library;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.ParameterDefinition;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.opencds.cqf.fhir.cql.EvaluationSettings;
import org.opencds.cqf.fhir.cr.cpg.r4.R4LibraryEvaluationService;
import org.opencds.cqf.fhir.utility.repository.InMemoryFhirRepository;
import org.springframework.stereotype.Component;

@Component
class DtrCqlEvaluator {

  static final String CQL = "text/cql";
  static final String CQL_IDENTIFIER = "text/cql-identifier";
  static final String CQF_LIBRARY = "http://hl7.org/fhir/StructureDefinition/cqf-library";
  static final String ELM_JSON = "application/elm+json";
  private static final String FHIR_MODEL = "{http://hl7.org/fhir}";
  private static final ObjectMapper JSON = new ObjectMapper();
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
    Bundle data = patientData(patient, chartData(questionnairePackage, selected, statement, scope));

    Parameters result =
        new R4LibraryEvaluationService(
                repository(questionnairePackage, selected), EvaluationSettings.getDefault())
            .evaluate(
                new IdType("Library", selected.getIdElement().getIdPart()),
                "Patient/" + patient.getIdPart(),
                List.of(statement),
                responseParameter(selected, scope),
                data,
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

  /**
   * The chart resources the statement reads, taken only from the form's own x-fhir-query results:
   * each type it retrieves must be a Library data requirement that a form query fetched.
   */
  private static List<Resource> chartData(
      DtrPackage questionnairePackage,
      Library library,
      String statement,
      Map<String, List<Base>> scope) {
    Set<String> declared = new HashSet<>();
    library.getDataRequirement().stream().map(DataRequirement::getType).forEach(declared::add);
    Map<String, String> queries = queryVariables(questionnairePackage);
    List<Resource> resources = new ArrayList<>();
    for (String type : retrievedTypes(library, statement)) {
      if ("Patient".equals(type)) {
        continue;
      }
      if (!declared.contains(type) || !queries.containsKey(type)) {
        throw new IllegalArgumentException("Unsupported CQL data requirement " + type);
      }
      List<Bundle> fetched =
          scope.getOrDefault(queries.get(type), List.of()).stream()
              .filter(Bundle.class::isInstance)
              .map(Bundle.class::cast)
              .toList();
      if (fetched.isEmpty()) {
        throw new IllegalArgumentException("CQL data for " + type + " is unavailable");
      }
      fetched.stream()
          .flatMap(bundle -> bundle.getEntry().stream())
          .map(Bundle.BundleEntryComponent::getResource)
          .filter(resource -> resource != null && type.equals(resource.fhirType()))
          .forEach(resources::add);
    }
    return resources;
  }

  /** Resource type to variable name for the form's x-fhir-query variables. */
  private static Map<String, String> queryVariables(DtrPackage questionnairePackage) {
    Map<String, String> queries = new HashMap<>();
    questionnairePackage
        .questionnaire()
        .getExtensionsByUrl(DtrPrepopulationService.VARIABLE)
        .forEach(
            variable -> {
              if (variable.getValue() instanceof Expression expression
                  && DtrExpressionEvaluator.FHIR_QUERY.equals(expression.getLanguage())
                  && expression.hasName()
                  && expression.getExpression().contains("?")) {
                queries.putIfAbsent(
                    expression
                        .getExpression()
                        .substring(0, expression.getExpression().indexOf('?')),
                    expression.getName());
              }
            });
    return queries;
  }

  /** The FHIR types the statement retrieves, following its references within the Library. */
  private static Set<String> retrievedTypes(Library library, String statement) {
    Map<String, List<JsonNode>> definitions = new HashMap<>();
    elm(library)
        .path("library")
        .path("statements")
        .path("def")
        .forEach(
            definition ->
                definitions
                    .computeIfAbsent(definition.path("name").asText(), k -> new ArrayList<>())
                    .add(definition));
    if (!definitions.containsKey(statement)) {
      throw new IllegalArgumentException("No CQL statement " + statement);
    }
    Set<String> types = new TreeSet<>();
    Set<String> visited = new HashSet<>();
    Deque<String> pending = new ArrayDeque<>(List.of(statement));
    while (!pending.isEmpty()) {
      String name = pending.pop();
      if (visited.add(name)) {
        definitions
            .getOrDefault(name, List.of())
            .forEach(definition -> collect(definition, types, pending));
      }
    }
    return types;
  }

  private static void collect(JsonNode node, Set<String> types, Deque<String> pending) {
    if (node.isObject()) {
      String type = node.path("type").asText();
      if (("ExpressionRef".equals(type) || "FunctionRef".equals(type)) && node.has("libraryName")) {
        throw new IllegalArgumentException("CQL statements from other libraries are not supported");
      }
      if ("Retrieve".equals(type)) {
        String dataType = node.path("dataType").asText();
        if (!dataType.startsWith(FHIR_MODEL)) {
          throw new IllegalArgumentException("Unsupported CQL data type " + dataType);
        }
        types.add(dataType.substring(FHIR_MODEL.length()));
      } else if ("ExpressionRef".equals(type) || "FunctionRef".equals(type)) {
        pending.push(node.path("name").asText());
      }
    }
    node.forEach(child -> collect(child, types, pending));
  }

  private static JsonNode elm(Library library) {
    byte[] elm =
        library.getContent().stream()
            .filter(content -> ELM_JSON.equals(content.getContentType()))
            .map(Attachment::getData)
            .filter(Objects::nonNull)
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("CQL Library has no compiled ELM"));
    try {
      return JSON.readTree(elm);
    } catch (IOException e) {
      throw new IllegalArgumentException("CQL Library ELM is not JSON", e);
    }
  }

  /** The answers so far, for a Library that declares a QuestionnaireResponse input parameter. */
  private static Parameters responseParameter(Library library, Map<String, List<Base>> scope) {
    QuestionnaireResponse response =
        scope.getOrDefault("resource", List.of()).stream()
            .filter(QuestionnaireResponse.class::isInstance)
            .map(QuestionnaireResponse.class::cast)
            .filter(answers -> !answers.isEmpty())
            .findFirst()
            .orElse(null);
    if (response == null) {
      return null;
    }
    Parameters parameters = new Parameters();
    library.getParameter().stream()
        .filter(parameter -> parameter.getUse() == ParameterDefinition.ParameterUse.IN)
        .filter(parameter -> "QuestionnaireResponse".equals(parameter.getType()))
        .forEach(
            parameter ->
                parameters.addParameter().setName(parameter.getName()).setResource(response));
    return parameters.hasParameter() ? parameters : null;
  }

  private static Bundle patientData(Patient patient, List<Resource> chart) {
    Bundle data = new Bundle().setType(Bundle.BundleType.COLLECTION);
    data.addEntry().setResource(patient);
    chart.stream()
        .filter(resource -> belongsTo(resource, patient))
        .forEach(resource -> data.addEntry().setResource(resource));
    return data;
  }

  private static boolean belongsTo(Resource resource, Patient patient) {
    return resource.getNamedProperty("subject") != null
        && resource.getNamedProperty("subject").getValues().stream()
            .filter(Reference.class::isInstance)
            .map(Reference.class::cast)
            .map(subject -> new IdType(subject.getReference()))
            .anyMatch(
                subject ->
                    "Patient".equals(subject.getResourceType())
                        && patient.getIdPart().equals(subject.getIdPart()));
  }

  private static String unquote(String identifier) {
    return identifier.length() > 1 && identifier.startsWith("\"") && identifier.endsWith("\"")
        ? identifier.substring(1, identifier.length() - 1)
        : identifier;
  }
}
