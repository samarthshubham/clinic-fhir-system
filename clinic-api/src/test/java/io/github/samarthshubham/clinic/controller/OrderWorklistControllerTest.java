package io.github.samarthshubham.clinic.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.samarthshubham.clinic.config.SecurityConfig;
import io.github.samarthshubham.clinic.dto.OrderWorklistResponse;
import io.github.samarthshubham.clinic.security.Role;
import io.github.samarthshubham.clinic.service.OrderWorklistService;
import io.github.samarthshubham.clinic.support.WithRole;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@WebMvcTest(OrderWorklistController.class)
@Import(SecurityConfig.class)
@WithRole(Role.CLINICIAN)
class OrderWorklistControllerTest {

  @Autowired private MockMvcTester mvc;
  @MockitoBean private OrderWorklistService worklist;

  @Test
  void defaultsToTheOrdersThatNeedAction() {
    when(worklist.worklist("needs-action"))
        .thenReturn(
            new OrderWorklistResponse(List.of(), new OrderWorklistResponse.Counts(0, 1, 2, 3)));

    assertThat(mvc.get().uri("/api/orders/worklist"))
        .hasStatusOk()
        .bodyJson()
        .isStrictlyEqualTo(
            """
            {"items":[],"counts":{"needsAction":0,"awaitingPayer":1,"open":2,"completed":3}}
            """);
  }

  @Test
  void rejectsAnUnknownView() {
    assertThat(mvc.get().uri("/api/orders/worklist?view=all"))
        .hasStatus(HttpStatus.BAD_REQUEST)
        .bodyJson()
        .extractingPath("$.message")
        .isEqualTo("view must be needs-action, awaiting-payer, open or completed");
    verifyNoInteractions(worklist);
  }
}
