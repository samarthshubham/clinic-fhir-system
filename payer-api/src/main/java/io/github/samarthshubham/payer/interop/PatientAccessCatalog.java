package io.github.samarthshubham.payer.interop;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Interceptor;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.rest.api.RestOperationTypeEnum;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.IResourceProvider;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.samarthshubham.payer.config.JwtConfig;
import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.hl7.fhir.instance.model.api.IBaseConformance;
import org.hl7.fhir.r4.model.CapabilityStatement;
import org.hl7.fhir.r4.model.Enumerations.SearchParamType;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
@Interceptor
public class PatientAccessCatalog {

  record Specification(
      List<String> profiles,
      Map<String, String> parameters,
      String profileVersion,
      List<String> revIncludes) {

    List<String> allowedRevIncludes() {
      return revIncludes == null ? List.of() : revIncludes;
    }

    Stream<String> profileForms(String profile) {
      return profileVersion != null && profiles.contains(profile)
          ? Stream.of(profile, profile + "|" + profileVersion)
          : Stream.of(profile);
    }

    Stream<String> indexedProfiles() {
      return profiles.stream().flatMap(this::profileForms);
    }
  }

  private final Map<String, Specification> specifications;
  private final List<IResourceProvider> providers;

  public PatientAccessCatalog(FhirContext context, IGenericClient store, ObjectMapper mapper)
      throws IOException {
    try (var in = new ClassPathResource("patient-access.json").getInputStream()) {
      specifications = mapper.readValue(in, new TypeReference<>() {});
    }
    providers =
        specifications.entrySet().stream()
            .map(
                entry ->
                    new PatientAccessProvider(
                        store,
                        context
                            .getResourceDefinition(entry.getKey())
                            .getImplementingClass()
                            .asSubclass(Resource.class),
                        entry.getValue()))
            .map(IResourceProvider.class::cast)
            .toList();
  }

  List<IResourceProvider> providers() {
    return providers;
  }

  @Hook(value = Pointcut.SERVER_INCOMING_REQUEST_PRE_HANDLED, order = -1000)
  public void scopeSearch(RequestDetails request) {
    if (request.getRestOperationType() != RestOperationTypeEnum.SEARCH_TYPE
        || !specifications.containsKey(request.getResourceName())) return;
    var token = ScopeInterceptor.currentToken();
    String member = token == null ? null : token.getClaimAsString(JwtConfig.PATIENT_CLAIM);
    if (member == null) return;
    String key = "Patient".equals(request.getResourceName()) ? "_id" : "patient";
    String value = "_id".equals(key) ? member : "Patient/" + member;
    Map<String, String[]> scoped = new LinkedHashMap<>(request.getParameters());
    String[] requested = scoped.get(key);
    if (requested != null
        && !Arrays.stream(requested).allMatch(id -> id.equals(member) || id.equals(value))) {
      throw new ForbiddenOperationException("Member access denied");
    }
    scoped.put(key, new String[] {value});
    request.setParameters(scoped);
  }

  @Hook(Pointcut.SERVER_CAPABILITY_STATEMENT_GENERATED)
  public void describe(IBaseConformance statement) {
    for (var resource : ((CapabilityStatement) statement).getRestFirstRep().getResource()) {
      var spec = specifications.get(resource.getType());
      if (spec != null) {
        spec.profiles().forEach(resource::addSupportedProfile);
        spec.allowedRevIncludes().forEach(resource::addSearchRevInclude);
        resource.getSearchParam().clear();
        spec.parameters()
            .forEach(
                (name, type) ->
                    resource
                        .addSearchParam()
                        .setName(name)
                        .setType(SearchParamType.fromCode(type)));
      }
    }
  }
}
