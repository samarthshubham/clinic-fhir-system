package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.model.api.TemporalPrecisionEnum;
import ca.uhn.fhir.parser.DataFormatException;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import io.github.samarthshubham.payer.security.SmartPermission;
import io.github.samarthshubham.payer.security.SmartScope;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import org.hl7.fhir.r4.model.InstantType;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;

public record ProviderExportRequest(Map<String, List<String>> values, List<String> exportTypes) {
  private static final Set<String> PARAMS =
      Set.of("_type", "_since", "_until", "_typeFilter", "_outputFormat", "exportType", "patient");
  private static final Set<String> FORMATS =
      Set.of("application/fhir+ndjson", "application/ndjson", "ndjson");
  private static final String EXPORT_PREFIX = "hl7.fhir.us.davinci-pdex#provider-";
  public static final List<String> PROVIDER_EXPORTS =
      List.of(EXPORT_PREFIX + "download", EXPORT_PREFIX + "delta", EXPORT_PREFIX + "snapshot");
  public static final List<String> PAYER_TO_PAYER_EXPORTS =
      List.of("hl7.fhir.us.davinci-pdex#payertopayer");
  private static final List<String> AVAILABLE_TYPES =
      List.of(
          "Condition",
          "Coverage",
          "Encounter",
          "ExplanationOfBenefit",
          "MedicationDispense",
          "Observation",
          "Patient");

  public ProviderExportRequest(Map<String, List<String>> values) {
    this(values, PROVIDER_EXPORTS);
  }

  public ProviderExportRequest {
    values = Map.copyOf(values);
    exportTypes = List.copyOf(exportTypes);
    values.forEach(
        (key, entries) -> {
          if (!PARAMS.contains(key)
              || entries.stream().anyMatch(String::isBlank)
              || (entries.size() != 1 && !Set.of("patient", "_typeFilter").contains(key))) {
            throw new InvalidRequestException("Unsupported or repeated export parameter");
          }
        });
    String exportType = one("exportType", exportTypes.getFirst(), values);
    if (!exportTypes.contains(exportType)) {
      throw new InvalidRequestException("Unsupported PDex exportType");
    }
    String since = one("_since", null, values);
    String until = one("_until", null, values);
    if ((EXPORT_PREFIX + "delta").equals(exportType) && since == null) {
      throw new InvalidRequestException("A provider delta requires _since");
    }
    OffsetDateTime start = instant(since);
    OffsetDateTime end = instant(until);
    if (start != null && end != null && start.isAfter(end)) {
      throw new InvalidRequestException("_since must be at or before _until");
    }
    if (!FORMATS.contains(one("_outputFormat", "ndjson", values))) {
      throw new InvalidRequestException("Export output must be NDJSON");
    }
  }

  SortedSet<String> cohort(Set<String> attributed) {
    SortedSet<String> members = new TreeSet<>(attributed);
    if (values.containsKey("patient")) {
      members.retainAll(values.get("patient"));
    }
    return members;
  }

  long rejectedPatients(Set<String> cohort) {
    return values.getOrDefault("patient", List.of()).stream()
        .distinct()
        .filter(patient -> !cohort.contains(patient))
        .count();
  }

  List<String> types(List<SmartScope> scopes) {
    var allowed = AVAILABLE_TYPES.stream().filter(type -> canRead(scopes, type)).toList();
    if (allowed.isEmpty() && !values.containsKey("_type")) {
      throw new ForbiddenOperationException("Read scope is required for exported resources");
    }
    String types = one("_type", String.join(",", allowed), values);
    var requested = Arrays.stream(types.split(",", -1)).distinct().toList();
    if (!AVAILABLE_TYPES.containsAll(requested)) {
      throw new InvalidRequestException("Unsupported export resource type");
    }
    if (!allowed.containsAll(requested)) {
      throw new ForbiddenOperationException(
          "Read scope is required for every exported resource type");
    }
    return requested;
  }

  Parameters upstream(Set<String> cohort, List<String> types) {
    Parameters parameters = new Parameters();
    parameters.addParameter("_type", String.join(",", types));
    parameters.addParameter("_outputFormat", "application/fhir+ndjson");
    for (String instant : List.of("_since", "_until")) {
      String value = one(instant, null, values);
      if (value != null) {
        parameters.addParameter(instant, new InstantType(value));
      }
    }
    for (String filter : values.getOrDefault("_typeFilter", List.of())) {
      int separator = filter.indexOf('?');
      if (separator < 1 || !types.contains(filter.substring(0, separator))) {
        throw new InvalidRequestException("_typeFilter must name an exported resource type");
      }
      parameters.addParameter("_typeFilter", new StringType(filter));
    }
    for (String member : cohort) {
      parameters.addParameter("patient", new Reference(member));
    }
    return parameters;
  }

  static boolean canRead(List<SmartScope> scopes, String type) {
    return scopes.stream()
        .anyMatch(
            scope ->
                scope.context() == SmartScope.Context.SYSTEM
                    && scope.grants(type, SmartPermission.READ));
  }

  private static OffsetDateTime instant(String value) {
    if (value == null) {
      return null;
    }
    try {
      var parsed = new InstantType(value);
      if (parsed.getPrecision() == TemporalPrecisionEnum.SECOND
          || parsed.getPrecision() == TemporalPrecisionEnum.MILLI) {
        return OffsetDateTime.parse(value);
      }
    } catch (DateTimeParseException | DataFormatException | IllegalArgumentException e) {
      throw new InvalidRequestException("Export dates must be FHIR instants");
    }
    throw new InvalidRequestException("Export dates must be FHIR instants");
  }

  private static String one(String name, String fallback, Map<String, List<String>> values) {
    return values.containsKey(name) ? values.get(name).getFirst() : fallback;
  }
}
