package io.github.samarthshubham.payer.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.samarthshubham.payer.config.SecurityConfig;
import io.github.samarthshubham.payer.dto.PriorAuthMetricsResponse;
import io.github.samarthshubham.payer.dto.PriorAuthMetricsResponse.Outcome;
import io.github.samarthshubham.payer.security.Role;
import io.github.samarthshubham.payer.service.PriorAuthMetricsService;
import io.github.samarthshubham.payer.support.WithRole;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@WebMvcTest(PriorAuthMetricsController.class)
@Import(SecurityConfig.class)
class PriorAuthMetricsControllerTest {

  private static final String PATH = "/api/metrics/prior-auth";

  @Autowired private MockMvcTester mvc;
  @MockitoBean private PriorAuthMetricsService service;

  @Test
  @WithRole(Role.UM_REVIEWER)
  void returnsDefaultPeriodWithOnlyAggregateData() {
    when(service.report("30d"))
        .thenReturn(
            new PriorAuthMetricsResponse(
                "30d", 4, new Outcome(1, 25), new Outcome(1, 25), new Outcome(2, 50), 395.0));

    assertThat(mvc.get().uri(PATH))
        .hasStatusOk()
        .bodyJson()
        .isStrictlyEqualTo(
            """
        {"period":"30d","total":4,"approved":{"count":1,"percent":25.0},
         "denied":{"count":1,"percent":25.0},"pended":{"count":2,"percent":50.0},
         "medianDecisionSeconds":395.0}
        """);
  }

  @Test
  @WithRole(Role.PAYER_ADMIN)
  void delegatesTheRequestedPeriod() {
    when(service.report("90d"))
        .thenReturn(
            new PriorAuthMetricsResponse(
                "90d", 0, new Outcome(0, 0), new Outcome(0, 0), new Outcome(0, 0), null));
    assertThat(mvc.get().uri(PATH).param("period", "90d"))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$.period")
        .isEqualTo("90d");
  }

  @Test
  @WithRole(Role.PAYER_ADMIN)
  void rejectsUnsupportedPeriods() {
    assertThat(mvc.get().uri(PATH).param("period", "999d"))
        .hasStatus(HttpStatus.BAD_REQUEST)
        .bodyJson()
        .extractingPath("$.status")
        .isEqualTo(400);
    verifyNoInteractions(service);
  }
}
