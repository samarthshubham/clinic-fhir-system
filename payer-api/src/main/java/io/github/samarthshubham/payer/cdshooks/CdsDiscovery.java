package io.github.samarthshubham.payer.cdshooks;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record CdsDiscovery(List<Service> services) {

  static final String CRD_VERSION_EXTENSION = "davinci-crd.version";
  static final String CRD_VERSION = "2.2";
  static final String CONFIGURATION_OPTIONS_EXTENSION = "davinci-crd.configuration-options";
  static final String COVERAGE_INFO_OPTION = "coverage-info";

  public static CdsDiscovery of(CrdHook... hooks) {
    return new CdsDiscovery(
        Arrays.stream(hooks)
            .map(
                hook ->
                    new Service(
                        hook.hook(),
                        hook.title(),
                        hook.description(),
                        hook.serviceId(),
                        hook.prefetch(),
                        extension()))
            .toList());
  }

  private static Map<String, Object> extension() {
    Map<String, Object> extension = new LinkedHashMap<>();
    extension.put(CONFIGURATION_OPTIONS_EXTENSION, List.of(coverageInfoOption()));
    extension.put(CRD_VERSION_EXTENSION, List.of(CRD_VERSION));
    return extension;
  }

  private static ConfigurationOption coverageInfoOption() {
    return new ConfigurationOption(
        COVERAGE_INFO_OPTION,
        "boolean",
        "Coverage information",
        "Return coverage-information cards and system actions. When false, the response has no"
            + " coverage-information content.",
        true);
  }

  public record ConfigurationOption(
      String code,
      String type,
      String name,
      String description,
      @JsonProperty("default") boolean defaultValue) {}

  public record Service(
      String hook,
      String title,
      String description,
      String id,
      Map<String, String> prefetch,
      Map<String, Object> extension) {}
}
