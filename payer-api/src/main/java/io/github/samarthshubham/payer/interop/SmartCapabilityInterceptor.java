package io.github.samarthshubham.payer.interop;

import ca.uhn.fhir.interceptor.api.Hook;
import ca.uhn.fhir.interceptor.api.Interceptor;
import ca.uhn.fhir.interceptor.api.Pointcut;
import org.hl7.fhir.instance.model.api.IBaseConformance;
import org.hl7.fhir.r4.model.CapabilityStatement;
import org.hl7.fhir.r4.model.CapabilityStatement.CapabilityStatementRestComponent;
import org.hl7.fhir.r4.model.CapabilityStatement.CapabilityStatementRestSecurityComponent;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;

@Interceptor
public class SmartCapabilityInterceptor {

  static final String SECURITY_SERVICE_SYSTEM =
      "http://terminology.hl7.org/CodeSystem/restful-security-service";

  @Hook(Pointcut.SERVER_CAPABILITY_STATEMENT_GENERATED)
  public void advertiseSmartSecurity(IBaseConformance capabilityStatement) {
    for (CapabilityStatementRestComponent rest :
        ((CapabilityStatement) capabilityStatement).getRest()) {
      CapabilityStatementRestSecurityComponent security =
          new CapabilityStatementRestSecurityComponent()
              .addService(
                  new CodeableConcept(
                      new Coding(SECURITY_SERVICE_SYSTEM, "SMART-on-FHIR", "SMART-on-FHIR")))
              .setDescription(
                  "SMART Backend Services client_credentials tokens with v2 system scopes;"
                      + " member tokens with patient scopes. Authorization endpoints and methods"
                      + " are published at .well-known/smart-configuration");
      rest.setSecurity(security);
    }
  }
}
