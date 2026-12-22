package io.github.samarthshubham.payer.interop;

import ca.uhn.fhir.rest.annotation.Operation;
import ca.uhn.fhir.rest.annotation.OperationParam;
import ca.uhn.fhir.rest.server.IResourceProvider;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import io.github.samarthshubham.payer.service.ValueSetExpansionService;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.UriType;
import org.hl7.fhir.r4.model.ValueSet;
import org.springframework.stereotype.Component;

@Component
public class ValueSetExpandProvider implements IResourceProvider {

  public static final String OPERATION = "$expand";

  private final ValueSetExpansionService expansions;

  public ValueSetExpandProvider(ValueSetExpansionService expansions) {
    this.expansions = expansions;
  }

  @Override
  public Class<? extends IBaseResource> getResourceType() {
    return ValueSet.class;
  }

  @Operation(
      name = OPERATION,
      idempotent = true,
      canonicalUrl = "http://hl7.org/fhir/OperationDefinition/ValueSet-expand")
  public ValueSet expand(
      @OperationParam(name = "url", min = 1, max = 1) UriType url,
      @OperationParam(name = "filter", max = 1) StringType filter) {
    if (url == null || url.isEmpty()) {
      throw new InvalidRequestException("The url parameter is required");
    }
    return expansions.expand(
        url.getValue(), filter == null || filter.isEmpty() ? null : filter.getValue());
  }
}
