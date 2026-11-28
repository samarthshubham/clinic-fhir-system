package io.github.samarthshubham.clinic.interop;

import ca.uhn.fhir.context.FhirContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import javax.crypto.spec.SecretKeySpec;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
public class CdexSecurity {

  static final String PATH = "/fhir/Task";

  @Bean
  @Order(1)
  SecurityFilterChain cdexSecurityChain(
      HttpSecurity http,
      FhirContext fhir,
      CdexAudit audit,
      @Value("${clinic.cdex.system-secret}") String secret)
      throws Exception {
    http.securityMatcher("/fhir/**")
        .csrf(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            auth ->
                auth.requestMatchers(HttpMethod.POST, PATH)
                    .access(
                        (authentication, request) ->
                            new AuthorizationDecision(authorized(authentication.get())))
                    .anyRequest()
                    .denyAll())
        .oauth2ResourceServer(
            oauth ->
                oauth
                    .jwt(
                        jwt ->
                            jwt.decoder(decoder(secret))
                                .jwtAuthenticationConverter(new JwtAuthenticationConverter()))
                    .authenticationEntryPoint(
                        (request, response, e) ->
                            error(
                                fhir,
                                response,
                                401,
                                OperationOutcome.IssueType.LOGIN,
                                "A valid system credential is required.")))
        .exceptionHandling(
            exceptions ->
                exceptions.accessDeniedHandler(
                    (request, response, e) ->
                        error(
                            fhir,
                            response,
                            403,
                            OperationOutcome.IssueType.FORBIDDEN,
                            "The system credential cannot create a Task.")))
        .addFilterBefore(new AuditFilter(audit), BearerTokenAuthenticationFilter.class);
    return http.build();
  }

  private static boolean authorized(Authentication auth) {
    if (!(auth
        instanceof
        org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
            token)) {
      return false;
    }
    var jwt = token.getToken();
    return "payer-api".equals(jwt.getSubject())
        && "payer-api".equals(jwt.getClaimAsString("client_id"))
        && "access".equals(jwt.getClaimAsString("token_type"))
        && jwt.getAudience() != null
        && jwt.getAudience().contains("clinic-api")
        && jwt.getExpiresAt() != null
        && !jwt.hasClaim("patient")
        && token.getAuthorities().stream()
            .anyMatch(authority -> "SCOPE_system/Task.c".equals(authority.getAuthority()));
  }

  private static JwtDecoder decoder(String secret) {
    byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
    if (bytes.length < 32) {
      return token -> {
        throw new BadJwtException("CDex is not configured");
      };
    }
    var decoder =
        NimbusJwtDecoder.withSecretKey(new SecretKeySpec(bytes, "HmacSHA256"))
            .macAlgorithm(MacAlgorithm.HS256)
            .build();
    decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer("payer-api"));
    return decoder;
  }

  private static void error(
      FhirContext fhir,
      HttpServletResponse response,
      int status,
      OperationOutcome.IssueType code,
      String message)
      throws IOException {
    if (status == 401) {
      response.setHeader("WWW-Authenticate", "Bearer");
    }
    response.setStatus(status);
    response.setContentType(CdexTaskEndpoint.FHIR_JSON);
    response.getWriter().write(CdexTaskEndpoint.outcome(fhir, code, message));
  }

  private static final class AuditFilter extends OncePerRequestFilter {
    private final CdexAudit audit;

    private AuditFilter(CdexAudit audit) {
      this.audit = audit;
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
      int status = 500;
      try {
        chain.doFilter(request, response);
        status = response.getStatus();
      } finally {
        audit.record(
            authorized(SecurityContextHolder.getContext().getAuthentication()),
            status,
            (String) request.getAttribute(CdexTaskEndpoint.AUDIT_TASK));
      }
    }
  }
}
