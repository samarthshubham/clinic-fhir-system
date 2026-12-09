package io.github.samarthshubham.payer.interop;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.annotation.Operation;
import ca.uhn.fhir.rest.annotation.OperationParam;
import ca.uhn.fhir.rest.api.RequestTypeEnum;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.server.IResourceProvider;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import io.github.samarthshubham.payer.config.JwtConfig;
import io.github.samarthshubham.payer.service.MemberMatchService;
import io.github.samarthshubham.payer.service.ProviderBulkExport;
import io.github.samarthshubham.payer.service.ProviderExportRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.hl7.fhir.r4.model.Consent;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.springframework.stereotype.Component;

/** HRex member match and the member-scoped bulk export a partner payer runs after it. */
@Component
public class PayerToPayerProvider implements IResourceProvider {
  public static final String MEMBER_MATCH = "$member-match";
  private final MemberMatchService matches;
  private final ProviderBulkExport exports;
  private final FhirContext fhir;

  public PayerToPayerProvider(
      MemberMatchService matches, ProviderBulkExport exports, FhirContext fhir) {
    this.matches = matches;
    this.exports = exports;
    this.fhir = fhir;
  }

  @Override
  public Class<Patient> getResourceType() {
    return Patient.class;
  }

  @Operation(
      name = MEMBER_MATCH,
      canonicalUrl = "http://hl7.org/fhir/us/davinci-hrex/OperationDefinition/member-match")
  public Parameters memberMatch(
      @OperationParam(name = "MemberPatient", max = 1) Patient memberPatient,
      @OperationParam(name = "Consent", max = 1) Consent consent,
      @OperationParam(name = "CoverageToMatch", max = 1) Coverage coverageToMatch,
      @OperationParam(name = "CoverageToLink", max = 1) Coverage coverageToLink) {
    return matches.match(clientId(), memberPatient, coverageToMatch, coverageToLink, consent);
  }

  @Operation(
      name = ProviderAccessProvider.EXPORT,
      idempotent = true,
      manualRequest = true,
      manualResponse = true,
      canonicalUrl = "http://hl7.org/fhir/uv/bulkdata/OperationDefinition/patient-export")
  public void export(RequestDetails request, HttpServletResponse response) {
    String client = clientId();
    var cohort = matches.consentedCohort(client);
    ProviderAccessProvider.requireAsync(request);
    String job =
        exports.launch(
            client,
            cohort,
            ProviderAccessProvider.scopes(),
            new ProviderExportRequest(
                ProviderAccessProvider.localPatientReferences(fhir, request),
                ProviderExportRequest.PAYER_TO_PAYER_EXPORTS),
            request.getCompleteUrl());
    response.setHeader(
        "Content-Location", patientUrl(request, ProviderAccessProvider.STATUS) + "?job=" + job);
    response.setStatus(202);
  }

  @Operation(
      name = ProviderAccessProvider.STATUS,
      idempotent = true,
      deleteEnabled = true,
      manualResponse = true,
      manualRequest = true)
  public void status(RequestDetails request, HttpServletResponse response) throws IOException {
    String job = ProviderAccessProvider.query(request, "job", "[a-f0-9-]{36}");
    String client = clientId();
    if (request.getRequestType() == RequestTypeEnum.DELETE) {
      exports.cancel(client, matches.consentedCohort(client), ProviderAccessProvider.scopes(), job);
      response.setStatus(202);
      return;
    }
    var status =
        exports.status(
            client,
            matches.consentedCohort(client),
            ProviderAccessProvider.scopes(),
            job,
            patientUrl(request, ProviderAccessProvider.FILE) + "?job=" + job + "&file=");
    response.setHeader("Cache-Control", "no-store");
    if (status.manifest() == null) {
      response.setStatus(202);
      response.setHeader("Retry-After", status.retryAfter());
    } else {
      response.setContentType("application/json");
      response.getWriter().write(status.manifest().toString());
    }
  }

  @Operation(
      name = ProviderAccessProvider.FILE,
      idempotent = true,
      manualResponse = true,
      manualRequest = true)
  public void file(RequestDetails request, HttpServletResponse response) throws IOException {
    String job = ProviderAccessProvider.query(request, "job", "[a-f0-9-]{36}");
    String file = ProviderAccessProvider.query(request, "file", "(?:[0-9]{1,9}|errors)");
    String client = clientId();
    var cohort = matches.consentedCohort(client);
    response.setHeader("Cache-Control", "no-store");
    response.setContentType("application/fhir+ndjson");
    if ("errors".equals(file)) {
      exports.downloadErrors(
          client, cohort, ProviderAccessProvider.scopes(), job, response.getOutputStream());
    } else {
      exports.download(
          client,
          cohort,
          ProviderAccessProvider.scopes(),
          job,
          Integer.parseInt(file),
          response.getOutputStream());
    }
  }

  private static String patientUrl(RequestDetails request, String operation) {
    return request.getFhirServerBase() + "/Patient/" + operation;
  }

  private static String clientId() {
    var jwt = ScopeInterceptor.currentToken();
    String id = jwt == null ? null : jwt.getClaimAsString(JwtConfig.CLIENT_ID_CLAIM);
    if (id == null || jwt.hasClaim(JwtConfig.PATIENT_CLAIM)) {
      throw new ForbiddenOperationException("Payer client credentials required");
    }
    return id;
  }
}
