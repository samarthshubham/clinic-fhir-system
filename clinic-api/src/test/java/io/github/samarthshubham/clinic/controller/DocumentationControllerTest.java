package io.github.samarthshubham.clinic.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import io.github.samarthshubham.clinic.client.PayerApiException;
import io.github.samarthshubham.clinic.config.JwtConfig;
import io.github.samarthshubham.clinic.config.SecurityConfig;
import io.github.samarthshubham.clinic.dto.DocumentationAnswer;
import io.github.samarthshubham.clinic.dto.DocumentationCoding;
import io.github.samarthshubham.clinic.dto.DocumentationContext;
import io.github.samarthshubham.clinic.dto.DocumentationEnableWhen;
import io.github.samarthshubham.clinic.dto.DocumentationItem;
import io.github.samarthshubham.clinic.dto.DocumentationItemAnswers;
import io.github.samarthshubham.clinic.dto.DocumentationOption;
import io.github.samarthshubham.clinic.dto.DocumentationRequest;
import io.github.samarthshubham.clinic.dto.DocumentationResponse;
import io.github.samarthshubham.clinic.dto.DocumentationValue;
import io.github.samarthshubham.clinic.exception.DocumentationConflictException;
import io.github.samarthshubham.clinic.exception.DocumentationNotFoundException;
import io.github.samarthshubham.clinic.exception.DocumentationValidationException;
import io.github.samarthshubham.clinic.security.Role;
import io.github.samarthshubham.clinic.security.RolePermissions;
import io.github.samarthshubham.clinic.service.dtr.DtrService;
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

@WebMvcTest(DocumentationController.class)
@Import(SecurityConfig.class)
@WithRole(Role.ADMIN)
class DocumentationControllerTest {

  private static final String URI = "/api/service-requests/sr1/documentation";
  private static final DocumentationValue YES =
      new DocumentationValue(null, null, null, true, null, null, null);

  private static final DocumentationResponse FORM =
      new DocumentationResponse(
          "sr1",
          "qr1",
          "http://praxishealthplan.example/fhir/Questionnaire/echocardiogram",
          "Echocardiogram documentation",
          "in-progress",
          true,
          null,
          List.of(
              new DocumentationItem(
                  "prior-echo-done",
                  null,
                  "Prior echo?",
                  null,
                  "boolean",
                  true,
                  false,
                  false,
                  false,
                  false,
                  List.of(),
                  List.of(),
                  null,
                  null,
                  List.of(),
                  List.of(),
                  List.of(),
                  null,
                  List.of(),
                  List.of(new DocumentationAnswer(YES, true)),
                  List.of()),
              new DocumentationItem(
                  "current-symptoms",
                  "4",
                  "Symptoms",
                  "<div>Symptoms</div>",
                  "choice",
                  false,
                  true,
                  false,
                  false,
                  false,
                  List.of(
                      new DocumentationOption(
                          new DocumentationValue(
                              null,
                              null,
                              null,
                              null,
                              null,
                              null,
                              new DocumentationCoding("http://example.org", "none", "None")),
                          true,
                          null)),
                  List.of(new DocumentationEnableWhen("prior-echo-done", "=", YES)),
                  "all",
                  false,
                  List.of(),
                  List.of(),
                  List.of(),
                  null,
                  List.of(new DocumentationContext("On the chart", List.of("Heart failure"))),
                  List.of(),
                  List.of())));

  private static final String YES_JSON =
      """
      {"valueString":null,"valueInteger":null,"valueDecimal":null,"valueBoolean":true,
       "valueDate":null,"valueDateTime":null,"valueCoding":null,"valueQuantity":null,
       "valueReference":null,"valueAttachment":null}
      """;

  private static final String FORM_JSON =
      """
      {"serviceRequestId":"sr1","questionnaireResponseId":"qr1",
       "questionnaire":"http://praxishealthplan.example/fhir/Questionnaire/echocardiogram",
       "title":"Echocardiogram documentation","status":"in-progress",
       "signatureRequired":true,"signedAt":null,
       "items":[
        {"linkId":"prior-echo-done","prefix":null,"text":"Prior echo?","textXhtml":null,
         "type":"boolean","required":true,"repeats":false,"readOnly":false,"hidden":false,
         "calculated":false,"options":[],"enableWhen":[],"enableBehavior":null,
         "enabledByExpression":null,"mimeTypes":[],"unitOptions":[],"referenceResources":[],
         "lookupQuestionnaire":null,"context":[],
         "answers":[{"value":%1$s,"prefilled":true}],"items":[]},
        {"linkId":"current-symptoms","prefix":"4","text":"Symptoms",
         "textXhtml":"<div>Symptoms</div>","type":"choice","required":false,"repeats":true,
         "readOnly":false,"hidden":false,"calculated":false,
         "options":[{"value":{"valueString":null,"valueInteger":null,"valueDecimal":null,
          "valueBoolean":null,"valueDate":null,"valueDateTime":null,
          "valueCoding":{"system":"http://example.org","code":"none","display":"None"},
          "valueQuantity":null,"valueReference":null,"valueAttachment":null},
          "exclusive":true,"xhtml":null}],
         "enableWhen":[{"question":"prior-echo-done","operator":"=","answer":%1$s}],
         "enableBehavior":"all","enabledByExpression":false,"mimeTypes":[],"unitOptions":[],
         "referenceResources":[],"lookupQuestionnaire":null,
         "context":[{"label":"On the chart","values":["Heart failure"]}],
         "answers":[],"items":[]}]}
      """
          .formatted(YES_JSON);

  private static final String SAVE_BODY =
      """
      {"answers":[{"linkId":"prior-echo-done","values":[{"valueBoolean":true}]}]}
      """;

  private static final DocumentationRequest SAVE_REQUEST =
      new DocumentationRequest(
          List.of(new DocumentationItemAnswers("prior-echo-done", List.of(YES))));

  @Autowired private MockMvcTester mvc;

  @MockitoBean private DtrService dtrService;

  @Test
  void getReturnsTheForm() {
    when(dtrService.getDocumentation("sr1")).thenReturn(FORM);

    assertThat(mvc.get().uri(URI))
        .hasStatusOk()
        .hasContentType(MediaType.APPLICATION_JSON)
        .bodyJson()
        .isStrictlyEqualTo(FORM_JSON);
  }

  @Test
  void putSavesTheAnswersAsTheSignedInPractitioner() {
    when(dtrService.saveDocumentation(eq("sr1"), any(), eq("pr1"))).thenReturn(FORM);

    assertThat(
            mvc.put()
                .uri(URI)
                .with(
                    jwt()
                        .jwt(token -> token.claim(JwtConfig.PRACTITIONER_ID_CLAIM, "pr1"))
                        .authorities(RolePermissions.authoritiesFor(List.of(Role.CLINICIAN))))
                .contentType(MediaType.APPLICATION_JSON)
                .content(SAVE_BODY))
        .hasStatusOk()
        .bodyJson()
        .isStrictlyEqualTo(FORM_JSON);
    verify(dtrService).saveDocumentation("sr1", SAVE_REQUEST, "pr1");
  }

  @Test
  void completeAcceptsAnswers() {
    when(dtrService.completeDocumentation(eq("sr1"), any(), isNull())).thenReturn(FORM);

    assertThat(
            mvc.post()
                .uri(URI + "/complete")
                .contentType(MediaType.APPLICATION_JSON)
                .content(SAVE_BODY))
        .hasStatusOk();
    verify(dtrService).completeDocumentation("sr1", SAVE_REQUEST, null);
  }

  @Test
  void completeCarriesTheSignature() {
    when(dtrService.completeDocumentation(eq("sr1"), any(), isNull())).thenReturn(FORM);

    assertThat(
            mvc.post()
                .uri(URI + "/complete")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"answers":[],"signed":true}
                    """))
        .hasStatusOk();
    verify(dtrService)
        .completeDocumentation("sr1", new DocumentationRequest(List.of(), true), null);
  }

  @Test
  void evaluateReturnsTheFormForTheAnswersAsTheSignedInPractitioner() {
    when(dtrService.evaluateDocumentation(eq("sr1"), any(), eq("pr1"))).thenReturn(FORM);

    assertThat(
            mvc.post()
                .uri(URI + "/evaluate")
                .with(
                    jwt()
                        .jwt(token -> token.claim(JwtConfig.PRACTITIONER_ID_CLAIM, "pr1"))
                        .authorities(RolePermissions.authoritiesFor(List.of(Role.CLINICIAN))))
                .contentType(MediaType.APPLICATION_JSON)
                .content(SAVE_BODY))
        .hasStatusOk()
        .bodyJson()
        .isStrictlyEqualTo(FORM_JSON);
    verify(dtrService).evaluateDocumentation("sr1", SAVE_REQUEST, "pr1");
  }

  @Test
  void evaluateWithoutAnswersIsABadRequest() {
    assertThat(
            mvc.post().uri(URI + "/evaluate").contentType(MediaType.APPLICATION_JSON).content("{}"))
        .hasStatus(HttpStatus.BAD_REQUEST);
    verifyNoInteractions(dtrService);
  }

  @Test
  void completeWorksWithoutABody() {
    when(dtrService.completeDocumentation("sr1", null, null)).thenReturn(FORM);

    assertThat(mvc.post().uri(URI + "/complete")).hasStatusOk();
  }

  @Test
  void putWithoutAnswersIsABadRequest() {
    assertThat(mvc.put().uri(URI).contentType(MediaType.APPLICATION_JSON).content("{}"))
        .hasStatus(HttpStatus.BAD_REQUEST)
        .bodyJson()
        .extractingPath("$.message")
        .isEqualTo("must not be null");
    verifyNoInteractions(dtrService);
  }

  @Test
  void anAnswerWithoutALinkIdIsABadRequest() {
    assertThat(
            mvc.put()
                .uri(URI)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"answers\":[{\"values\":[]}]}"))
        .hasStatus(HttpStatus.BAD_REQUEST)
        .bodyJson()
        .extractingPath("$.message")
        .isEqualTo("must not be blank");
    verifyNoInteractions(dtrService);
  }

  @Test
  void missingRequiredItemsAreUnprocessable() {
    when(dtrService.completeDocumentation("sr1", null, null))
        .thenThrow(
            new DocumentationValidationException(
                "Required questions are not answered: symptom-onset-date"));

    assertThat(mvc.post().uri(URI + "/complete"))
        .hasStatus(HttpStatus.UNPROCESSABLE_ENTITY)
        .bodyJson()
        .isStrictlyEqualTo(
            """
            {"status":422,"message":"Required questions are not answered: symptom-onset-date"}
            """);
  }

  @Test
  void aCompletedFormIsAConflict() {
    when(dtrService.saveDocumentation(eq("sr1"), any(), isNull()))
        .thenThrow(new DocumentationConflictException("already completed"));

    assertThat(mvc.put().uri(URI).contentType(MediaType.APPLICATION_JSON).content(SAVE_BODY))
        .hasStatus(HttpStatus.CONFLICT)
        .bodyJson()
        .isStrictlyEqualTo("{\"status\":409,\"message\":\"already completed\"}");
  }

  @Test
  void anOrderWithoutDocumentationIsNotFound() {
    when(dtrService.getDocumentation("sr1"))
        .thenThrow(new DocumentationNotFoundException("no documentation"));

    assertThat(mvc.get().uri(URI))
        .hasStatus(HttpStatus.NOT_FOUND)
        .bodyJson()
        .isStrictlyEqualTo("{\"status\":404,\"message\":\"no documentation\"}");
  }

  @Test
  void anUnreachablePayerIsServiceUnavailableWithoutDetails() {
    when(dtrService.getDocumentation("sr1"))
        .thenThrow(new PayerApiException("payer-api answered with HTTP 500"));

    assertThat(mvc.get().uri(URI))
        .hasStatus(HttpStatus.SERVICE_UNAVAILABLE)
        .bodyJson()
        .isStrictlyEqualTo(
            """
            {"status":503,"message":"The payer could not be reached, so the documentation form is unavailable. Try again later."}
            """);
  }
}
