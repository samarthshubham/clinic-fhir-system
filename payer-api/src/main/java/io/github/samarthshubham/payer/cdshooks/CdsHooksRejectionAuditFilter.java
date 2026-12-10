package io.github.samarthshubham.payer.cdshooks;

import io.github.samarthshubham.payer.config.JwtConfig;
import io.github.samarthshubham.payer.service.AuditEventService;
import io.github.samarthshubham.payer.service.AuditEventService.InteropAudit;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.filter.OncePerRequestFilter;

public final class CdsHooksRejectionAuditFilter extends OncePerRequestFilter {

  private static final Pattern HOOK_PATH = Pattern.compile("/cds-services/([A-Za-z0-9-]{1,64})");

  private final AuditEventService audits;

  public CdsHooksRejectionAuditFilter(AuditEventService audits) {
    this.audits = audits;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    chain.doFilter(request, response);
    int status = response.getStatus();
    if (status != HttpStatus.UNAUTHORIZED.value() && status != HttpStatus.FORBIDDEN.value()) {
      return;
    }
    Matcher path = HOOK_PATH.matcher(request.getRequestURI());
    if (!HttpMethod.POST.matches(request.getMethod()) || !path.matches()) {
      return;
    }
    String serviceId = CrdHook.byServiceId(path.group(1)).map(CrdHook::serviceId).orElse("unknown");
    audits.record(
        new InteropAudit("cds-services/" + serviceId, null, clientId(), status, List.of()));
  }

  private static String clientId() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    return authentication != null && authentication.getPrincipal() instanceof Jwt jwt
        ? jwt.getClaimAsString(JwtConfig.CLIENT_ID_CLAIM)
        : null;
  }
}
