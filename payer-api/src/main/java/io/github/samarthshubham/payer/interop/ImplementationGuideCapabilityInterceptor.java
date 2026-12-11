package io.github.samarthshubham.payer.interop;

import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Interceptor;
import ca.uhn.fhir.interceptor.api.Pointcut;
import io.github.samarthshubham.payer.service.ProviderAttribution;
import java.util.List;
import org.hl7.fhir.instance.model.api.IBaseConformance;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.CapabilityStatement;

@Interceptor
public class ImplementationGuideCapabilityInterceptor {

  private final List<String> implementationGuides;
  private final List<String> instantiates;

  public ImplementationGuideCapabilityInterceptor(
      List<String> implementationGuides, List<String> instantiates) {
    this.implementationGuides = List.copyOf(implementationGuides);
    this.instantiates = List.copyOf(instantiates);
  }

  @Hook(Pointcut.SERVER_CAPABILITY_STATEMENT_GENERATED)
  public void listImplementationGuides(IBaseConformance capabilityStatement) {
    CapabilityStatement statement = (CapabilityStatement) capabilityStatement;
    statement.setImplementationGuide(
        implementationGuides.stream().map(CanonicalType::new).toList());
    statement.setInstantiates(instantiates.stream().map(CanonicalType::new).toList());
    statement.getRest().stream()
        .flatMap(rest -> rest.getResource().stream())
        .filter(resource -> "Group".equals(resource.getType()))
        .filter(
            resource ->
                resource.getOperation().stream()
                    .anyMatch(operation -> "davinci-data-export".equals(operation.getName())))
        .forEach(
            resource -> {
              resource.getSearchInclude().clear();
              resource.addSupportedProfile(ProviderAttribution.PROFILE);
              resource.addSupportedProfile(
                  "http://hl7.org/fhir/us/davinci-atr/StructureDefinition/atr-group");
            });
  }
}
