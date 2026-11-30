package io.github.samarthshubham.payer.interop;

import io.github.samarthshubham.payer.config.JwtConfig;
import io.github.samarthshubham.payer.service.AuditEventService;
import io.github.samarthshubham.payer.service.AuditEventService.InteropAudit;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.web.filter.OncePerRequestFilter;

public final class PatientAccessAuditFilter extends OncePerRequestFilter {
  private static final Pattern MEMBER_PATH =
      Pattern.compile(
          "/fhir/(Patient|Coverage|ExplanationOfBenefit|Encounter|Condition|Observation|MedicationDispense)(?:/([A-Za-z0-9.-]{1,64}|_search))?/?");
  private final AuditEventService audits;

  public PatientAccessAuditFilter(AuditEventService audits) {
    this.audits = audits;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    var path =
        MEMBER_PATH.matcher(request.getRequestURI().substring(request.getContextPath().length()));
    if (!path.matches()) {
      chain.doFilter(request, response);
      return;
    }
    int failure = 0;
    try {
      chain.doFilter(request, response);
    } catch (IOException | ServletException | RuntimeException e) {
      failure = 500;
      throw e;
    } finally {
      var jwt = ScopeInterceptor.currentToken();
      String patient = jwt == null ? null : jwt.getClaimAsString(JwtConfig.PATIENT_CLAIM);
      String client = jwt == null ? null : jwt.getClaimAsString(JwtConfig.CLIENT_ID_CLAIM);
      String interaction =
          path.group(2) == null || "_search".equals(path.group(2)) ? "search-type" : "read";
      audits.record(
          new InteropAudit(
              path.group(1) + "/" + interaction,
              null,
              client,
              failure == 0 ? response.getStatus() : failure,
              patient == null ? List.of() : List.of("Patient/" + patient)));
    }
  }
}
