package io.github.samarthshubham.payer.interop;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.DataFormatException;
import ca.uhn.fhir.rest.annotation.IdParam;
import ca.uhn.fhir.rest.annotation.Operation;
import ca.uhn.fhir.rest.annotation.OptionalParam;
import ca.uhn.fhir.rest.annotation.Read;
import ca.uhn.fhir.rest.annotation.Search;
import ca.uhn.fhir.rest.api.RequestTypeEnum;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.server.IResourceProvider;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import io.github.samarthshubham.payer.config.JwtConfig;
import io.github.samarthshubham.payer.security.SmartScope;
import io.github.samarthshubham.payer.service.ProviderBulkExport;
import io.github.samarthshubham.payer.service.ProviderExportRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Group;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.PrimitiveType;
import org.hl7.fhir.r4.model.Reference;
import org.springframework.stereotype.Component;

@Component
public class ProviderAccessProvider implements IResourceProvider {
  public static final String EXPORT = "$export";
  public static final String DAVINCI_EXPORT = "$davinci-data-export";
  public static final String STATUS = "$export-status";
  public static final String FILE = "$export-file";
  private final ProviderBulkExport exports;
  private final FhirContext fhir;

  public ProviderAccessProvider(ProviderBulkExport exports, FhirContext fhir) {
    this.exports = exports;
    this.fhir = fhir;
  }

  @Override
  public Class<Group> getResourceType() {
    return Group.class;
  }

  @Read
  public Group read(@IdParam IdType id) {
    return exports.group(clientId(), id.getIdPart());
  }

  @Search
  public Bundle search(
      @OptionalParam(name = "identifier") TokenParam identifier,
      @OptionalParam(name = "characteristic") TokenParam characteristic,
      RequestDetails request) {
    String client = clientId();
    String id = exports.groupId(client);
    Group group = exports.group(client, id);
    Bundle result = new Bundle().setType(Bundle.BundleType.SEARCHSET).setTotal(0);
    result.addLink().setRelation("self").setUrl(request.getCompleteUrl());
    boolean matchesIdentifier =
        identifier == null
            || group.getIdentifier().stream()
                .anyMatch(value -> matches(identifier, value.getSystem(), value.getValue()));
    boolean matchesCharacteristic =
        characteristic == null
            || group.getCharacteristic().stream()
                .flatMap(value -> value.getCode().getCoding().stream())
                .anyMatch(value -> matches(characteristic, value.getSystem(), value.getCode()));
    if (matchesIdentifier && matchesCharacteristic) {
      result
          .setTotal(1)
          .addEntry()
          .setFullUrl(request.getFhirServerBase() + "/Group/" + id)
          .setResource(group)
          .getSearch()
          .setMode(Bundle.SearchEntryMode.MATCH);
    }
    return result;
  }

  @Operation(
      name = EXPORT,
      idempotent = true,
      manualRequest = true,
      manualResponse = true,
      canonicalUrl = "http://hl7.org/fhir/uv/bulkdata/OperationDefinition/group-export")
  public void export(@IdParam IdType id, RequestDetails request, HttpServletResponse response) {
    launch(id, request, response);
  }

  @Operation(
      name = DAVINCI_EXPORT,
      manualRequest = true,
      manualResponse = true,
      canonicalUrl = "http://hl7.org/fhir/us/davinci-atr/OperationDefinition/davinci-data-export")
  public void davinciExport(
      @IdParam IdType id, RequestDetails request, HttpServletResponse response) {
    launch(id, request, response);
  }

  private void launch(IdType id, RequestDetails request, HttpServletResponse response) {
    requireAsync(request);
    String groupUrl = groupUrl(id, request);
    String job =
        exports.launch(
            clientId(),
            id.getIdPart(),
            scopes(),
            new ProviderExportRequest(localPatientReferences(fhir, request)),
            request.getCompleteUrl());
    response.setHeader("Content-Location", groupUrl + "/" + STATUS + "?job=" + job);
    response.setStatus(202);
  }

  @Operation(
      name = STATUS,
      idempotent = true,
      deleteEnabled = true,
      manualResponse = true,
      manualRequest = true)
  public void status(@IdParam IdType id, RequestDetails request, HttpServletResponse response)
      throws IOException {
    String job = query(request, "job", "[a-f0-9-]{36}");
    if (request.getRequestType() == RequestTypeEnum.DELETE) {
      exports.cancel(clientId(), id.getIdPart(), scopes(), job);
      response.setStatus(202);
      return;
    }
    var status =
        exports.status(
            clientId(),
            id.getIdPart(),
            scopes(),
            job,
            groupUrl(id, request) + "/" + FILE + "?job=" + job + "&file=");
    response.setHeader("Cache-Control", "no-store");
    if (status.manifest() == null) {
      response.setStatus(202);
      response.setHeader("Retry-After", status.retryAfter());
    } else {
      response.setContentType("application/json");
      response.getWriter().write(status.manifest().toString());
    }
  }

  @Operation(name = FILE, idempotent = true, manualResponse = true, manualRequest = true)
  public void file(@IdParam IdType id, RequestDetails request, HttpServletResponse response)
      throws IOException {
    String job = query(request, "job", "[a-f0-9-]{36}");
    String file = query(request, "file", "(?:[0-9]{1,9}|errors)");
    response.setHeader("Cache-Control", "no-store");
    response.setContentType("application/fhir+ndjson");
    if ("errors".equals(file)) {
      exports.downloadErrors(clientId(), id.getIdPart(), scopes(), job, response.getOutputStream());
    } else {
      exports.download(
          clientId(),
          id.getIdPart(),
          scopes(),
          job,
          Integer.parseInt(file),
          response.getOutputStream());
    }
  }

  static void requireAsync(RequestDetails request) {
    String prefer = Objects.toString(request.getHeader("Prefer"), "");
    if (Arrays.stream(prefer.split(","))
        .map(String::strip)
        .noneMatch("respond-async"::equalsIgnoreCase)) {
      throw new InvalidRequestException("Bulk export requires Prefer: respond-async");
    }
  }

  static Map<String, List<String>> localPatientReferences(
      FhirContext fhir, RequestDetails request) {
    var values = parameters(fhir, request);
    String base = request.getFhirServerBase() + "/";
    values.computeIfPresent(
        "patient",
        (name, references) ->
            references.stream()
                .map(
                    reference ->
                        reference.startsWith(base) ? reference.substring(base.length()) : reference)
                .toList());
    return values;
  }

  private static Map<String, List<String>> parameters(FhirContext fhir, RequestDetails request) {
    Map<String, List<String>> values = new HashMap<>();
    if (request.getRequestType() == RequestTypeEnum.GET) {
      request.getParameters().forEach((key, entries) -> values.put(key, List.of(entries)));
      return values;
    }
    if (!request.getParameters().isEmpty()) {
      throw new InvalidRequestException("Send export parameters in the FHIR Parameters body");
    }
    byte[] body = request.loadRequestContents();
    if (body.length == 0) {
      return values;
    }
    try {
      Parameters params =
          fhir.newJsonParser()
              .parseResource(Parameters.class, new String(body, StandardCharsets.UTF_8));
      for (var parameter : params.getParameter()) {
        String value =
            switch (parameter.getValue()) {
              case Reference reference when "patient".equals(parameter.getName()) ->
                  reference.getReference();
              case PrimitiveType<?> primitive when !"patient".equals(parameter.getName()) ->
                  primitive.primitiveValue();
              case null, default -> null;
            };
        if (!parameter.hasName() || value == null) {
          throw new InvalidRequestException("Invalid export parameter value");
        }
        values.computeIfAbsent(parameter.getName(), key -> new ArrayList<>()).add(value);
      }
      return values;
    } catch (DataFormatException e) {
      throw new InvalidRequestException("Expected a FHIR Parameters resource");
    }
  }

  static String query(RequestDetails request, String key, String pattern) {
    String[] values = request.getParameters().get(key);
    if (values == null || values.length != 1 || !values[0].matches(pattern)) {
      throw new InvalidRequestException("Invalid export job or file reference");
    }
    return values[0];
  }

  private static boolean matches(TokenParam filter, String system, String value) {
    return (filter.getSystem() == null || Objects.equals(filter.getSystem(), system))
        && Objects.equals(filter.getValue(), value);
  }

  private static String groupUrl(IdType id, RequestDetails request) {
    return request.getFhirServerBase() + "/Group/" + id.getIdPart();
  }

  private static String clientId() {
    var jwt = ScopeInterceptor.currentToken();
    String id = jwt == null ? null : jwt.getClaimAsString(JwtConfig.CLIENT_ID_CLAIM);
    if (id == null || jwt.hasClaim(JwtConfig.PATIENT_CLAIM)) {
      throw new ForbiddenOperationException("Provider client credentials required");
    }
    return id;
  }

  static List<SmartScope> scopes() {
    return SmartScope.parseAll(
        ScopeInterceptor.currentToken().getClaimAsString(JwtConfig.SCOPE_CLAIM));
  }
}
