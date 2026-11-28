package io.github.samarthshubham.clinic.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.samarthshubham.clinic.config.SecurityConfig;
import io.github.samarthshubham.clinic.dto.FormularyResponse;
import io.github.samarthshubham.clinic.dto.FormularyResponse.Drug;
import io.github.samarthshubham.clinic.exception.FormularyUnavailableException;
import io.github.samarthshubham.clinic.security.Role;
import io.github.samarthshubham.clinic.service.FormularyService;
import io.github.samarthshubham.clinic.support.WithRole;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@WebMvcTest(FormularyController.class)
@Import(SecurityConfig.class)
@WithRole(Role.CLINICIAN)
class FormularyControllerTest {

  @Autowired private MockMvcTester mvc;
  @MockitoBean private FormularyService formulary;

  @Test
  void returnsPlanAndDrugBenefitHintsAsJson() {
    when(formulary.search("p1", "metformin"))
        .thenReturn(
            new FormularyResponse(
                "Gold PPO",
                List.of(
                    new Drug(
                        "metformin hydrochloride 500 MG Oral Tablet",
                        List.of("Generic"),
                        false,
                        true,
                        List.of("60 tablets per 30 days")))));

    assertThat(
            mvc.get()
                .uri("/api/formulary")
                .param("patientId", "p1")
                .param("drugName", " metformin "))
        .hasStatusOk()
        .hasContentType(MediaType.APPLICATION_JSON)
        .bodyJson()
        .isStrictlyEqualTo(
            """
              {"planName":"Gold PPO","drugs":[{"name":"metformin hydrochloride 500 MG Oral Tablet",
                "tiers":["Generic"],"priorAuthorization":false,"quantityLimit":true,
                "quantityLimitDetails":["60 tablets per 30 days"]}]}
              """);
  }

  @Test
  void rejectsMalformedPatientAndBlankSearch() {
    assertThat(
            mvc.get().uri("/api/formulary").param("patientId", "other/p1").param("drugName", " "))
        .hasStatus(HttpStatus.BAD_REQUEST);
    verifyNoInteractions(formulary);
  }

  @Test
  @WithRole(Role.PATIENT)
  void deniesPatients() {
    assertThat(mvc.get().uri("/api/formulary?patientId=p1&drugName=metformin"))
        .hasStatus(HttpStatus.FORBIDDEN);
    verifyNoInteractions(formulary);
  }

  @Test
  void translatesPayerFailureToPlainJson() {
    when(formulary.search("p1", "metformin")).thenThrow(new FormularyUnavailableException());
    assertThat(mvc.get().uri("/api/formulary?patientId=p1&drugName=metformin"))
        .hasStatus(HttpStatus.SERVICE_UNAVAILABLE)
        .bodyJson()
        .extractingPath("$.message")
        .isEqualTo("The payer formulary could not be checked");
  }
}
