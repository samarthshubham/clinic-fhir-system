package io.github.samarthshubham.payer.config;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.server.IResourceProvider;
import io.github.samarthshubham.payer.interop.ClaimSubmitProvider;
import io.github.samarthshubham.payer.interop.OperationScope;
import io.github.samarthshubham.payer.interop.PatientAccessCatalog;
import io.github.samarthshubham.payer.interop.PayerFhirServer;
import io.github.samarthshubham.payer.interop.PublicPayerCatalog;
import io.github.samarthshubham.payer.interop.QuestionnairePackageProvider;
import io.github.samarthshubham.payer.security.SmartPermission;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RestfulServerConfig {

  @Bean
  public ServletRegistrationBean<PayerFhirServer> fhirServlet(
      FhirContext fhirContext,
      ImplementationGuideProperties implementationGuides,
      ObjectProvider<IResourceProvider> resourceProviders,
      ObjectProvider<OperationScope> operationScopes,
      PublicPayerCatalog directory,
      PatientAccessCatalog patientAccess) {
    ServletRegistrationBean<PayerFhirServer> registration =
        new ServletRegistrationBean<>(
            new PayerFhirServer(
                fhirContext,
                implementationGuides.canonicals(),
                resourceProviders.orderedStream().toList(),
                operationScopes.orderedStream().toList(),
                directory,
                patientAccess),
            "/fhir/*");
    registration.setName("fhirServlet");
    registration.setLoadOnStartup(1);
    return registration;
  }

  @Bean
  ServletRegistrationBean<io.github.samarthshubham.payer.interop.SmartDiscoveryServlet>
      smartDiscovery(com.fasterxml.jackson.databind.ObjectMapper mapper, AuthProperties auth) {
    return new ServletRegistrationBean<>(
        new io.github.samarthshubham.payer.interop.SmartDiscoveryServlet(mapper, auth),
        "/fhir/.well-known/smart-configuration");
  }

  @Bean
  public OperationScope claimSubmitScope() {
    return new OperationScope(ClaimSubmitProvider.OPERATION, "Claim", SmartPermission.CREATE, true);
  }

  @Bean
  public OperationScope claimAttachmentScope() {
    return new OperationScope(ClaimSubmitProvider.ATTACH, "Claim", SmartPermission.CREATE, true);
  }

  @Bean
  public OperationScope claimInquiryScope() {
    return new OperationScope(ClaimSubmitProvider.INQUIRE, "Claim", SmartPermission.READ, true);
  }

  @Bean
  public OperationScope questionnairePackageScope() {
    return new OperationScope(
        QuestionnairePackageProvider.OPERATION, "Questionnaire", SmartPermission.READ, true);
  }
}
