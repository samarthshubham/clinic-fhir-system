package io.github.samarthshubham.payer.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import io.github.samarthshubham.payer.config.SecurityConfig;
import io.github.samarthshubham.payer.controller.PriorAuthMetricsController;
import io.github.samarthshubham.payer.security.Role;
import io.github.samarthshubham.payer.service.PriorAuthMetricsService;
import io.github.samarthshubham.payer.support.WithRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@WebMvcTest(PriorAuthMetricsController.class)
@Import(SecurityConfig.class)
@ExtendWith(OutputCaptureExtension.class)
class GlobalExceptionHandlerTest {

  private static final String PATH = "/api/metrics/prior-auth";

  @Autowired private MockMvcTester mvc;
  @MockitoBean private PriorAuthMetricsService service;

  @Test
  @WithRole(Role.UM_REVIEWER)
  void unexpectedExceptionBecomesGenericInternalServerErrorAndIsLogged(CapturedOutput output) {
    when(service.report("30d"))
        .thenThrow(new IllegalStateException("NPE in metrics query for member 4471"));

    assertThat(mvc.get().uri(PATH))
        .hasStatus(HttpStatus.INTERNAL_SERVER_ERROR)
        .hasContentType(MediaType.APPLICATION_JSON)
        .bodyJson()
        .isStrictlyEqualTo(
            """
            {"status":500,"message":"Something went wrong. Try again later."}
            """);
    assertThat(output)
        .contains("Unhandled exception")
        .contains("java.lang.IllegalStateException: NPE in metrics query for member 4471")
        .contains("at io.github.samarthshubham.payer");
  }

  @Test
  @WithRole(Role.UM_REVIEWER)
  void frameworkErrorsKeepTheirStatus() {
    assertThat(mvc.post().uri(PATH))
        .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
        .bodyJson()
        .extractingPath("$.status")
        .isEqualTo(405);
  }

  @Test
  @WithMockUser(authorities = "member:read")
  void missingAuthorityStaysForbidden() {
    assertThat(mvc.get().uri(PATH))
        .hasStatus(HttpStatus.FORBIDDEN)
        .bodyJson()
        .isStrictlyEqualTo(
            """
            {"status":403,"message":"Access denied"}
            """);
  }
}
