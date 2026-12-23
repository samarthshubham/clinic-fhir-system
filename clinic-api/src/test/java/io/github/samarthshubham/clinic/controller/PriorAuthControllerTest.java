package io.github.samarthshubham.clinic.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.samarthshubham.clinic.config.SecurityConfig;
import io.github.samarthshubham.clinic.dto.CdexDocument;
import io.github.samarthshubham.clinic.dto.PriorAuthResponse;
import io.github.samarthshubham.clinic.dto.PriorAuthResponse.Status;
import io.github.samarthshubham.clinic.exception.PasSubmissionUnavailableException;
import io.github.samarthshubham.clinic.security.Role;
import io.github.samarthshubham.clinic.service.pas.PriorAuthService;
import io.github.samarthshubham.clinic.support.WithRole;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@WebMvcTest(PriorAuthController.class)
@Import(SecurityConfig.class)
@WithRole(Role.CLINICIAN)
class PriorAuthControllerTest {

  private static final String PATH = "/api/prior-auths";
  private static final String REQUEST =
      """
      {"orderId":"order-1","placeOfService":"11","serviceCategory":"1"}
      """;
  @Autowired private MockMvcTester mvc;
  @MockitoBean private PriorAuthService priorAuths;

  @Test
  void submitsAndReturnsTheOrderDecision() {
    when(priorAuths.submit(any()))
        .thenReturn(
            new PriorAuthResponse("order-1", Status.APPROVED, "PA-1", null, null, null, null));
    assertThat(mvc.post().uri(PATH).contentType(MediaType.APPLICATION_JSON).content(REQUEST))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$.authorizationNumber")
        .isEqualTo("PA-1");
  }

  @Test
  void listsAuthorizationStatusForTheRequestedPatient() {
    when(priorAuths.list("patient-1"))
        .thenReturn(
            List.of(
                new PriorAuthResponse(
                    "order-1",
                    Status.DENIED,
                    null,
                    "reason",
                    "Clinical criteria not met",
                    null,
                    null),
                new PriorAuthResponse(
                    "order-2",
                    Status.PENDED,
                    null,
                    null,
                    null,
                    OffsetDateTime.parse("2026-08-27T15:15:00Z"),
                    null)));
    var body = assertThat(mvc.get().uri(PATH).param("patientId", "patient-1")).hasStatusOk();
    body.bodyJson().extractingPath("$[0].denialReason").isEqualTo("Clinical criteria not met");
    body.bodyJson().extractingPath("$[1].decisionDueAt").isEqualTo("2026-08-27T15:15:00Z");
  }

  @Test
  void validatesOrderAndBillingBeforeCallingTheService() {
    assertThat(
            mvc.post()
                .uri(PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"orderId\":\"Patient/p1\",\"placeOfService\":\"x\",\"serviceCategory\":\"1\"}"))
        .hasStatus(HttpStatus.BAD_REQUEST);
    verifyNoInteractions(priorAuths);
  }

  @Test
  void listsDocumentMetadataForASavedOrder() {
    when(priorAuths.documentChoices("order-1"))
        .thenReturn(List.of(new CdexDocument(CdexDocument.Kind.NOTE, "visit-1", "Visit note")));

    assertThat(mvc.get().uri(PATH + "/order-1/documents"))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$[0].id")
        .isEqualTo("visit-1");
  }

  @Test
  void validatesNestedDocumentSelectionsBeforeSubmitting() {
    String invalid =
        """
        {"orderId":"order-1","placeOfService":"11","serviceCategory":"1",
         "documents":[{"kind":"NOTE","id":"Encounter/visit-1"}]}
        """;

    assertThat(mvc.post().uri(PATH).contentType(MediaType.APPLICATION_JSON).content(invalid))
        .hasStatus(HttpStatus.BAD_REQUEST);
    verifyNoInteractions(priorAuths);
  }

  @Test
  void reportsAnUnavailablePayerWithTheMatchingAction() {
    when(priorAuths.submit(any())).thenThrow(new PasSubmissionUnavailableException("Try again."));
    assertThat(mvc.post().uri(PATH).contentType(MediaType.APPLICATION_JSON).content(REQUEST))
        .hasStatus(HttpStatus.SERVICE_UNAVAILABLE)
        .bodyJson()
        .extractingPath("$.message")
        .isEqualTo("Try again.");
  }
}
