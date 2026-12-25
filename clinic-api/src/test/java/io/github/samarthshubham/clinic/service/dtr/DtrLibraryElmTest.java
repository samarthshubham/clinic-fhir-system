package io.github.samarthshubham.clinic.service.dtr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.core.util.Separators;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.cqframework.cql.cql2elm.CqlCompilerOptions;
import org.cqframework.cql.cql2elm.CqlTranslator;
import org.cqframework.cql.cql2elm.LibraryManager;
import org.cqframework.cql.cql2elm.ModelManager;
import org.cqframework.cql.elm.serializing.jackson.ElmJsonLibraryReader;
import org.cqframework.cql.elm.serializing.jackson.ElmJsonMapper;
import org.hl7.elm.r1.ExpressionDef;
import org.hl7.elm.r1.Library;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.opencds.cqf.fhir.cql.EvaluationSettings;

/**
 * Keeps the compiled ELM in the payer's DTR Libraries and Questionnaires in step with their CQL.
 * Regenerate with {@code ./mvnw test -Dtest=DtrLibraryElmTest -Ddtr.elm.write=true}.
 */
class DtrLibraryElmTest {

  static final String ELM_JSON = "application/elm+json";
  static final String ALTERNATIVE_EXPRESSION =
      "http://hl7.org/fhir/us/davinci-dtr/StructureDefinition/alternativeExpression";
  private static final List<String> FORMS =
      List.of(
          "continuous-glucose-monitor",
          "echocardiogram",
          "home-oxygen",
          "mri-lumbar-spine",
          "polysomnography");
  private static final String CQF_LIBRARY = "http://hl7.org/fhir/StructureDefinition/cqf-library";
  private static final Pattern QUALIFIED_STATEMENT =
      Pattern.compile("^(?:\"[^\"]+\"|[A-Za-z_][A-Za-z0-9_]*)\\.(.+)$");
  private static final Path LIBRARIES = Path.of("..", "terminology", "libraries");
  private static final Path QUESTIONNAIRES = Path.of("..", "terminology", "questionnaires");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String REGENERATE =
      "stale ELM: run ./mvnw test -Dtest=DtrLibraryElmTest -Ddtr.elm.write=true";

  @ParameterizedTest
  @ValueSource(
      strings = {
        "continuous-glucose-monitor",
        "echocardiogram",
        "home-oxygen",
        "mri-lumbar-spine",
        "polysomnography"
      })
  void libraryCarriesTheElmCompiledFromItsCql(String form) throws IOException {
    JsonNode library = read("terminology/libraries/library-" + form + ".json");
    CqlTranslator compiled = compile(attachment(library, DtrCqlEvaluator.CQL));

    assertThat(contentTypes(library)).containsExactly(DtrCqlEvaluator.CQL, ELM_JSON);
    assertThat(JSON.readTree(attachment(library, ELM_JSON)))
        .as(REGENERATE)
        .isEqualTo(JSON.readTree(compiled.toJson()));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "continuous-glucose-monitor",
        "echocardiogram",
        "home-oxygen",
        "mri-lumbar-spine",
        "polysomnography"
      })
  void storedElmReadsBackAsTheLibraryItNames(String form) throws IOException {
    JsonNode library = read("terminology/libraries/library-" + form + ".json");

    Library elm = new ElmJsonLibraryReader().read(attachment(library, ELM_JSON));

    assertThat(elm.getIdentifier().getId()).isEqualTo(library.path("name").asText());
    assertThat(elm.getIdentifier().getVersion()).isEqualTo(library.path("version").asText());
    assertThat(elm.getStatements().getDef()).isNotEmpty();
  }

  @ParameterizedTest
  @MethodSource("questionnaires")
  void everyCqlExpressionCarriesTheCompiledElmOfItsStatement(Path file) throws IOException {
    JsonNode questionnaire = JSON.readTree(file.toFile());

    for (JsonNode expression : cqlExpressions(questionnaire)) {
      CqlTranslator compiled = compile(attachment(libraryOf(questionnaire), DtrCqlEvaluator.CQL));
      assertThat(alternatives(expression))
          .as("alternativeExpression of %s; %s", expression.path("expression").asText(), REGENERATE)
          .singleElement()
          .satisfies(
              alternative -> {
                assertThat(alternative.path("language").asText()).isEqualTo(ELM_JSON);
                assertThat(JSON.readTree(alternative.path("expression").asText()))
                    .as(REGENERATE)
                    .isEqualTo(JSON.readTree(statementElm(compiled, expression)));
              });
    }
  }

  @Test
  void theMriFormHasCqlExpressionsToCheck() throws IOException {
    assertThat(
            cqlExpressions(read("terminology/questionnaires/questionnaire-mri-lumbar-spine.json")))
        .hasSize(7);
  }

  @Test
  void attachmentLookupNamesTheRegenerateCommandWhenElmIsMissing() {
    JsonNode cqlOnly =
        JSON.createObjectNode()
            .put("url", "http://example.org/Library/cql-only")
            .set(
                "content",
                JSON.createArrayNode()
                    .add(JSON.createObjectNode().put("contentType", DtrCqlEvaluator.CQL)));

    assertThatThrownBy(() -> attachment(cqlOnly, ELM_JSON))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("-Ddtr.elm.write=true");
  }

  @Test
  @EnabledIfSystemProperty(named = "dtr.elm.write", matches = "true")
  void writeCompiledElm() throws IOException {
    for (String form : FORMS) {
      Path file = LIBRARIES.resolve("library-" + form + ".json");
      ObjectNode library = (ObjectNode) JSON.readTree(file.toFile());
      CqlTranslator compiled = compile(attachment(library, DtrCqlEvaluator.CQL));
      ArrayNode content = JSON.createArrayNode();
      for (JsonNode existing : library.withArray("content")) {
        if (!ELM_JSON.equals(existing.path("contentType").asText())) {
          content.add(existing);
        }
      }
      content
          .addObject()
          .put("contentType", ELM_JSON)
          .put("data", Base64.getEncoder().encodeToString(compact(compiled.toJson())));
      library.set("content", content);
      write(file, library);
    }
    for (Path file : questionnaires()) {
      JsonNode questionnaire = JSON.readTree(file.toFile());
      List<JsonNode> expressions = cqlExpressions(questionnaire);
      if (expressions.isEmpty()) {
        continue;
      }
      CqlTranslator compiled = compile(attachment(libraryOf(questionnaire), DtrCqlEvaluator.CQL));
      for (JsonNode expression : expressions) {
        ArrayNode extensions = JSON.createArrayNode();
        for (JsonNode extension : expression.path("extension")) {
          if (!ALTERNATIVE_EXPRESSION.equals(extension.path("url").asText())) {
            extensions.add(extension);
          }
        }
        extensions
            .addObject()
            .put("url", ALTERNATIVE_EXPRESSION)
            .putObject("valueExpression")
            .put("language", ELM_JSON)
            .put("expression", statementElm(compiled, expression));
        ((ObjectNode) expression).set("extension", extensions);
      }
      write(file, questionnaire);
    }
  }

  /** Compiles with the engine's options minus annotations, which elm-jackson serializes badly. */
  private static CqlTranslator compile(String cql) {
    CqlCompilerOptions options = new CqlCompilerOptions();
    options
        .getOptions()
        .addAll(
            EvaluationSettings.getDefault().getCqlOptions().getCqlCompilerOptions().getOptions());
    options.getOptions().remove(CqlCompilerOptions.Options.EnableAnnotations);
    CqlTranslator translator =
        CqlTranslator.fromText(cql, new LibraryManager(new ModelManager(), options));
    assertThat(translator.getErrors()).as("CQL errors").isEmpty();
    return translator;
  }

  private static List<Path> questionnaires() throws IOException {
    try (Stream<Path> files = Files.list(QUESTIONNAIRES)) {
      return files.filter(file -> file.toString().endsWith(".json")).sorted().toList();
    }
  }

  private static JsonNode libraryOf(JsonNode questionnaire) throws IOException {
    for (JsonNode extension : questionnaire.path("extension")) {
      if (CQF_LIBRARY.equals(extension.path("url").asText())) {
        for (String form : FORMS) {
          JsonNode library = read("terminology/libraries/library-" + form + ".json");
          String canonical = library.path("url").asText() + "|" + library.path("version").asText();
          if (canonical.equals(extension.path("valueCanonical").asText())) {
            return library;
          }
        }
      }
    }
    throw new AssertionError(questionnaire.path("url").asText() + " names no stored CQL Library");
  }

  private static String statementElm(CqlTranslator compiled, JsonNode expression)
      throws IOException {
    String statement = statementName(expression.path("expression").asText());
    ExpressionDef definition =
        compiled.toELM().getStatements().getDef().stream()
            .filter(def -> statement.equals(def.getName()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("No CQL statement '" + statement + "'"));
    return JSON.readTree(ElmJsonMapper.getMapper().writeValueAsString(definition)).toString();
  }

  private static String statementName(String identifier) {
    Matcher qualified = QUALIFIED_STATEMENT.matcher(identifier.trim());
    String statement = qualified.matches() ? qualified.group(1) : identifier.trim();
    return statement.length() > 1 && statement.startsWith("\"") && statement.endsWith("\"")
        ? statement.substring(1, statement.length() - 1)
        : statement;
  }

  private static List<JsonNode> cqlExpressions(JsonNode node) {
    List<JsonNode> found = new ArrayList<>();
    collectCqlExpressions(node, found);
    return found;
  }

  private static void collectCqlExpressions(JsonNode node, List<JsonNode> found) {
    if (node.isObject()) {
      JsonNode expression = node.get("valueExpression");
      if (expression != null
          && DtrCqlEvaluator.isCql(
              new org.hl7.fhir.r4.model.Expression()
                  .setLanguage(expression.path("language").asText()))) {
        found.add(expression);
      }
      node.forEach(child -> collectCqlExpressions(child, found));
    } else if (node.isArray()) {
      node.forEach(child -> collectCqlExpressions(child, found));
    }
  }

  private static List<JsonNode> alternatives(JsonNode expression) {
    List<JsonNode> alternatives = new ArrayList<>();
    for (JsonNode extension : expression.path("extension")) {
      if (ALTERNATIVE_EXPRESSION.equals(extension.path("url").asText())) {
        alternatives.add(extension.path("valueExpression"));
      }
    }
    return alternatives;
  }

  private static List<String> contentTypes(JsonNode library) {
    List<String> types = new ArrayList<>();
    library.path("content").forEach(content -> types.add(content.path("contentType").asText()));
    return types;
  }

  private static String attachment(JsonNode library, String contentType) {
    for (JsonNode content : library.path("content")) {
      if (contentType.equals(content.path("contentType").asText())) {
        return new String(
            Base64.getDecoder().decode(content.path("data").asText()), StandardCharsets.UTF_8);
      }
    }
    throw new AssertionError(
        library.path("url").asText() + " has no " + contentType + " attachment; " + REGENERATE);
  }

  private static byte[] compact(String json) throws IOException {
    return JSON.writeValueAsBytes(JSON.readTree(json));
  }

  private static JsonNode read(String resource) throws IOException {
    try (var in = DtrLibraryElmTest.class.getClassLoader().getResourceAsStream(resource)) {
      assertThat(in).as(resource).isNotNull();
      return JSON.readTree(in);
    }
  }

  private static void write(Path file, JsonNode json) throws IOException {
    DefaultPrettyPrinter printer =
        new DefaultPrettyPrinter(
                Separators.createDefaultInstance()
                    .withObjectFieldValueSpacing(Separators.Spacing.AFTER)
                    .withArrayEmptySeparator("")
                    .withObjectEmptySeparator(""))
            .withObjectIndenter(new DefaultIndenter("  ", "\n"))
            .withArrayIndenter(new DefaultIndenter("  ", "\n"));
    Files.writeString(file, JSON.writer(printer).writeValueAsString(json) + "\n");
  }
}
