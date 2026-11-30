package io.github.samarthshubham.payer.interop;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Interceptor;
import ca.uhn.fhir.interceptor.api.Pointcut;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.IResourceProvider;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.hl7.fhir.instance.model.api.IBaseConformance;
import org.hl7.fhir.r4.model.CapabilityStatement;
import org.hl7.fhir.r4.model.Enumerations.SearchParamType;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
@Interceptor
public class PatientAccessCatalog {

  record Specification(List<String> profiles, Map<String, String> parameters) {}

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

  @Hook(Pointcut.SERVER_CAPABILITY_STATEMENT_GENERATED)
  public void describe(IBaseConformance statement) {
    for (var resource : ((CapabilityStatement) statement).getRestFirstRep().getResource()) {
      var spec = specifications.get(resource.getType());
      if (spec != null) {
        spec.profiles().forEach(resource::addSupportedProfile);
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
