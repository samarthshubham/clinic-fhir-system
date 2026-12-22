package io.github.samarthshubham.payer.config;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.server.IResourceProvider;
import io.github.samarthshubham.payer.interop.ClaimSubmitProvider;
import io.github.samarthshubham.payer.interop.OperationScope;
import io.github.samarthshubham.payer.interop.PatientAccessCatalog;
import io.github.samarthshubham.payer.interop.PayerFhirServer;
import io.github.samarthshubham.payer.interop.PayerToPayerProvider;
import io.github.samarthshubham.payer.interop.ProviderAccessProvider;
import io.github.samarthshubham.payer.interop.PublicPayerCatalog;
import io.github.samarthshubham.payer.interop.QuestionnairePackageProvider;
import io.github.samarthshubham.payer.interop.ValueSetExpandProvider;
import io.github.samarthshubham.payer.security.SmartPermission;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(ProviderAccessProperties.class)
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
                implementationGuides.instantiates(),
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
  OperationScope groupExportScope() {
    return providerOperation(ProviderAccessProvider.EXPORT);
  }

  @Bean
  OperationScope davinciExportScope() {
    return providerOperation(ProviderAccessProvider.DAVINCI_EXPORT);
  }

  @Bean
  OperationScope exportStatusScope() {
    return providerOperation(ProviderAccessProvider.STATUS);
  }

  @Bean
  OperationScope exportFileScope() {
    return providerOperation(ProviderAccessProvider.FILE);
  }

  private static OperationScope providerOperation(String name) {
    return new OperationScope(name, "Group", SmartPermission.READ, true);
  }

  @Bean
  OperationScope memberMatchScope() {
    return payerToPayerOperation(PayerToPayerProvider.MEMBER_MATCH);
  }

  @Bean
  OperationScope patientExportScope() {
    return payerToPayerOperation(ProviderAccessProvider.EXPORT);
  }

  @Bean
  OperationScope patientExportStatusScope() {
    return payerToPayerOperation(ProviderAccessProvider.STATUS);
  }

  @Bean
  OperationScope patientExportFileScope() {
    return payerToPayerOperation(ProviderAccessProvider.FILE);
  }

  private static OperationScope payerToPayerOperation(String name) {
    return new OperationScope(name, "Patient", SmartPermission.READ, true);
  }

  @Bean
  public OperationScope questionnairePackageScope() {
    return new OperationScope(
        QuestionnairePackageProvider.OPERATION, "Questionnaire", SmartPermission.READ, true);
  }

  @Bean
  OperationScope nextQuestionScope() {
    return new OperationScope(
        QuestionnairePackageProvider.NEXT_QUESTION, "Questionnaire", SmartPermission.READ, true);
  }

  @Bean
  OperationScope valueSetExpandScope() {
    return new OperationScope(
        ValueSetExpandProvider.OPERATION, "ValueSet", SmartPermission.READ, true, "Questionnaire");
  }

  @Bean
  public OperationScope logQuestionnaireErrorsScope() {
    return new OperationScope(
        QuestionnairePackageProvider.LOG_ERRORS, "Questionnaire", SmartPermission.READ, true);
  }
}
