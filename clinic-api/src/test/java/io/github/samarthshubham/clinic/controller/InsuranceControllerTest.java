package io.github.samarthshubham.clinic.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import io.github.samarthshubham.clinic.config.JwtConfig;
import io.github.samarthshubham.clinic.config.SecurityConfig;
import io.github.samarthshubham.clinic.dto.InsuranceResponse;
import io.github.samarthshubham.clinic.exception.InsuranceUnavailableException;
import io.github.samarthshubham.clinic.service.InsuranceService;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(InsuranceController.class)
@Import(SecurityConfig.class)
class InsuranceControllerTest {
  @Autowired private MockMvcTester mvc;
  @MockitoBean private InsuranceService insurance;

  @Test
  void returnsAnUncacheableJsonSummaryForTheSignedInPatient() {
    var coverage =
        new InsuranceResponse.Coverage(
            "Praxis Health Plan",
            "Praxis Gold PPO",
            "PHP-10001",
            "active",
            LocalDate.of(2026, 1, 1),
            null);
    when(insurance.get("p1")).thenReturn(new InsuranceResponse(coverage, List.of(), List.of()));

    assertThat(mvc.get().uri("/api/patients/p1/insurance").with(ownPatient()))
        .hasStatusOk()
        .hasHeader(HttpHeaders.CACHE_CONTROL, "no-store")
        .bodyJson()
        .isStrictlyEqualTo(
            """
            {"coverage":{"payerName":"Praxis Health Plan","planName":"Praxis Gold PPO",
            "memberId":"PHP-10001","status":"active","periodStart":"2026-01-01","periodEnd":null},
            "priorAuthorizations":[],"claims":[]}
            """);
  }

  @Test
  void usesTheClinicErrorShapeWhenPayerIsUnavailable() {
    when(insurance.get("p1")).thenThrow(new InsuranceUnavailableException());
    assertThat(mvc.get().uri("/api/patients/p1/insurance").with(ownPatient()))
        .hasStatus(HttpStatus.SERVICE_UNAVAILABLE)
        .bodyJson()
        .extractingPath("$.status")
        .isEqualTo(503);
  }

  private static RequestPostProcessor ownPatient() {
    return jwt()
        .jwt(token -> token.claim(JwtConfig.PATIENT_ID_CLAIM, "p1"))
        .authorities(new SimpleGrantedAuthority("ROLE_PATIENT"));
  }
}
