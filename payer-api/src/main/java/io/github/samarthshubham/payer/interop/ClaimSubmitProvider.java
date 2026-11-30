package io.github.samarthshubham.payer.interop;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.DataFormatException;
import ca.uhn.fhir.rest.annotation.Operation;
import ca.uhn.fhir.rest.annotation.OperationParam;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.server.IResourceProvider;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import io.github.samarthshubham.payer.config.JwtConfig;
import io.github.samarthshubham.payer.service.CdexAttachmentService;
import io.github.samarthshubham.payer.service.ClaimInquiryService;
import io.github.samarthshubham.payer.service.ClaimSubmitService;
import jakarta.servlet.http.HttpServletResponse;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Claim;
import org.hl7.fhir.r4.model.Parameters;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

@Component
public class ClaimSubmitProvider implements IResourceProvider {

  public static final String OPERATION = "$submit";

  public static final String INQUIRE = "$inquire";

  public static final String ATTACH = "$submit-attachment";

  private final ClaimSubmitService claimSubmitService;
  private final CdexAttachmentService attachments;
  private final FhirContext fhir;
  private final ClaimInquiryService claimInquiryService;

  public ClaimSubmitProvider(
      ClaimSubmitService claimSubmitService,
      ClaimInquiryService claimInquiryService,
      CdexAttachmentService attachments,
      FhirContext fhir) {
    this.claimSubmitService = claimSubmitService;
    this.attachments = attachments;
    this.fhir = fhir;
    this.claimInquiryService = claimInquiryService;
  }

  @Override
  public Class<? extends IBaseResource> getResourceType() {
    return Claim.class;
  }

  @Operation(
      name = OPERATION,
      idempotent = false,
      canonicalUrl = "http://hl7.org/fhir/us/davinci-pas/OperationDefinition/Claim-submit")
  public Bundle submit(@OperationParam(name = "resource", min = 1, max = 1) Bundle bundle) {
    if (bundle == null) {
      throw new InvalidRequestException("Send the PAS request Bundle as the resource parameter");
    }
    return claimSubmitService.submit(bundle, clientId());
  }

  @Operation(
      name = INQUIRE,
      idempotent = true,
      canonicalUrl = "http://hl7.org/fhir/us/davinci-pas/OperationDefinition/Claim-inquiry")
  public Parameters inquire(@OperationParam(name = "resource", min = 1, max = 1) Bundle bundle) {
    if (bundle == null) {
      throw new InvalidRequestException("Send the PAS inquiry Bundle as the resource parameter");
    }
    return claimInquiryService.inquire(bundle, clientId());
  }

  @Operation(
      name = ATTACH,
      manualRequest = true,
      manualResponse = true,
      canonicalUrl = "http://hl7.org/fhir/us/davinci-cdex/OperationDefinition/submit-attachment")
  public void submitAttachment(RequestDetails request, HttpServletResponse response) {
    Parameters parameters;
    try {
      parameters =
          fhir.newJsonParser()
              .parseResource(
                  Parameters.class,
                  new String(
                      request.loadRequestContents(), java.nio.charset.StandardCharsets.UTF_8));
    } catch (DataFormatException e) {
      throw new InvalidRequestException("Expected CDex attachment Parameters in FHIR JSON");
    }
    attachments.submit(parameters, clientId());
    response.setStatus(200);
  }

  private static String clientId() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    return authentication != null && authentication.getPrincipal() instanceof Jwt jwt
        ? jwt.getClaimAsString(JwtConfig.CLIENT_ID_CLAIM)
        : null;
  }
}
