package io.github.samarthshubham.clinic.support;

import static org.assertj.core.api.Assertions.assertThat;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.IParser;
import ca.uhn.fhir.parser.StrictErrorHandler;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class GoldenFixturesTest {

  private static final List<String> FOLDERS =
      List.of("provider", "crd", "dtr", "pas", "cdex", "pdex", "plan-net", "formulary");

  @Test
  void everyIgFolderIsOnTheTestClasspath() throws URISyntaxException {
    Path root = fixturesRoot();
    assertThat(FOLDERS).allSatisfy(folder -> assertThat(root.resolve(folder)).isDirectory());
  }

  @Test
  void conformanceResourcesAreOnTheTestClasspath() throws URISyntaxException {
    Path root = terminologyRoot();
    assertThat(List.of("valuesets", "questionnaires", "libraries"))
        .allSatisfy(folder -> assertThat(root.resolve(folder)).isDirectory());
  }

  @ParameterizedTest
  @MethodSource("goldenFiles")
  void goldenFileIsStrictlyParseableR4(Path file) throws IOException {
    IParser parser =
        FhirContext.forR4Cached().newJsonParser().setParserErrorHandler(new StrictErrorHandler());
    JsonNode json = new ObjectMapper().readTree(file.toFile());
    if (json.path("services").isArray()) {
      return;
    }
    List<JsonNode> resources = fhirResources(json);
    assertThat(resources).as("FHIR resources in %s", file).isNotEmpty();
    for (JsonNode resource : resources) {
      assertThat(parser.parseResource(resource.toString())).isNotNull();
    }
  }

  @Test
  void cdsHooksJsonYieldsItsOutermostEmbeddedResources() throws IOException {
    JsonNode hook =
        new ObjectMapper()
            .readTree(
                "{\"context\":{\"draftOrders\":{\"resourceType\":\"Bundle\",\"entry\":[{\"resource\":"
                    + "{\"resourceType\":\"ServiceRequest\"}}]}},"
                    + "\"prefetch\":{\"patient\":{\"resourceType\":\"Patient\"},\"missing\":null}}");

    assertThat(fhirResources(hook))
        .extracting(resource -> resource.path("resourceType").asText())
        .containsExactly("Bundle", "Patient");
  }

  static List<JsonNode> fhirResources(JsonNode json) {
    List<JsonNode> resources = new ArrayList<>();
    collectOutermostResources(json, resources);
    return resources;
  }

  private static void collectOutermostResources(JsonNode node, List<JsonNode> resources) {
    if (node.isObject() && node.has("resourceType")) {
      resources.add(node);
    } else if (node.isContainerNode()) {
      node.forEach(child -> collectOutermostResources(child, resources));
    }
  }

  static Stream<Path> goldenFiles() throws IOException, URISyntaxException {
    List<Path> json = new ArrayList<>();
    for (Path root : List.of(fixturesRoot(), terminologyRoot())) {
      try (Stream<Path> files = Files.walk(root)) {
        files.filter(f -> f.toString().endsWith(".json")).forEach(json::add);
      }
    }
    assertThat(json).isNotEmpty();
    return json.stream().sorted();
  }

  private static Path fixturesRoot() throws URISyntaxException {
    return Path.of(GoldenFixturesTest.class.getResource("/fixtures/davinci").toURI());
  }

  private static Path terminologyRoot() throws URISyntaxException {
    return Path.of(GoldenFixturesTest.class.getResource("/terminology").toURI());
  }
}
