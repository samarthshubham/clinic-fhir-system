package io.github.samarthshubham.clinic.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import io.github.samarthshubham.clinic.config.JwtConfig;
import io.github.samarthshubham.clinic.config.SecurityConfig;
import io.github.samarthshubham.clinic.dto.MessageActor;
import io.github.samarthshubham.clinic.dto.MessageResponse;
import io.github.samarthshubham.clinic.dto.MessageThreadResponse;
import io.github.samarthshubham.clinic.dto.NewThreadRequest;
import io.github.samarthshubham.clinic.dto.PageResponse;
import io.github.samarthshubham.clinic.dto.ReplyRequest;
import io.github.samarthshubham.clinic.dto.UnreadCountResponse;
import io.github.samarthshubham.clinic.exception.MessageRequestException;
import io.github.samarthshubham.clinic.exception.MessagingUnavailableException;
import io.github.samarthshubham.clinic.exception.ResourceNotFoundException;
import io.github.samarthshubham.clinic.security.Role;
import io.github.samarthshubham.clinic.security.RolePermissions;
import io.github.samarthshubham.clinic.service.MessageService;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(MessageController.class)
@Import(SecurityConfig.class)
class MessageControllerTest {

  private static final String TOPIC = "Home cuff reads higher in the mornings";
  private static final String TEXT =
      "My home cuff reads about 150 over 95 most mornings since the dose change.";
  private static final OffsetDateTime SENT = OffsetDateTime.parse("2026-12-01T08:30:00Z");
  private static final MessageActor TONY = MessageActor.patient("p1", "Tony Stark");
  private static final MessageActor DR_PATEL = MessageActor.careTeam("pr1", "Anika Patel");
  private static final MessageThreadResponse TONY_THREAD =
      new MessageThreadResponse(
          "c1",
          "p1",
          "Tony Stark",
          TOPIC,
          "open",
          SENT,
          TEXT,
          "patient",
          0,
          null,
          List.of(new MessageResponse("c1", "patient", "Tony Stark", TEXT, SENT, null)));

  @Autowired private MockMvcTester mvc;
  @MockitoBean private MessageService messageService;

  @BeforeEach
  void threadOwners() {
    when(messageService.patientIdOfThread(anyString())).thenReturn(Optional.empty());
    when(messageService.patientIdOfThread("c1")).thenReturn(Optional.of("p1"));
  }

  @Test
  void aPatientStartsAConversationAsThemselfEvenWhenTheBodyNamesSomeoneElse() {
    when(messageService.startThread(eq(TONY), any())).thenReturn(TONY_THREAD);

    assertThat(
            mvc.post()
                .uri("/api/messages/threads")
                .with(patient("p1"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"patientId":"p2","topic":"  %s  ","text":"  %s\\n"}
                    """
                        .formatted(TOPIC, TEXT)))
        .hasStatus(HttpStatus.CREATED)
        .bodyJson()
        .isLenientlyEqualTo(
            """
            {"id":"c1","patientId":"p1","patientName":"Tony Stark","status":"open",
             "lastSenderType":"patient","unreadCount":0,
             "messages":[{"id":"c1","senderType":"patient","senderName":"Tony Stark",
                          "sentAt":"2026-12-01T08:30:00Z","readAt":null}]}
            """);

    verify(messageService).startThread(TONY, new NewThreadRequest("p2", TOPIC, TEXT));
  }

  @Test
  void patientAGetsNotFoundForPatientBsConversationAndCannotPostIntoIt() {
    var otherPatient = patient("p2");

    assertThat(mvc.get().uri("/api/messages/threads/c1").with(otherPatient))
        .hasStatus(HttpStatus.NOT_FOUND)
        .bodyJson()
        .isStrictlyEqualTo(
            """
            {"status":404,"message":"Conversation with id 'c1' not found"}
            """);
    assertThat(
            mvc.post()
                .uri("/api/messages/threads/c1/replies")
                .with(otherPatient)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Hello\"}"))
        .hasStatus(HttpStatus.NOT_FOUND);
    assertThat(mvc.post().uri("/api/messages/threads/c1/read").with(otherPatient))
        .hasStatus(HttpStatus.NOT_FOUND);
    assertThat(mvc.get().uri("/api/messages/threads/missing").with(patient("p1")))
        .hasStatus(HttpStatus.NOT_FOUND);

    verify(messageService, never()).openThread(any(), anyString());
    verify(messageService, never()).reply(any(), anyString(), any());
  }

  @Test
  void aPatientListFilteredToAnotherPatientIsNotFound() {
    when(messageService.listThreads(TONY, null, "p2"))
        .thenThrow(new ResourceNotFoundException("Patient", "p2"));

    assertThat(mvc.get().uri("/api/messages/threads?patientId=p2").with(patient("p1")))
        .hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void aPatientOpensAndRepliesToTheirOwnConversation() {
    when(messageService.openThread(TONY, "c1")).thenReturn(TONY_THREAD);
    when(messageService.reply(TONY, "c1", new ReplyRequest("Thanks")))
        .thenReturn(new MessageResponse("c2", "patient", "Tony Stark", "Thanks", SENT, null));

    assertThat(mvc.get().uri("/api/messages/threads/c1").with(patient("p1")))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$.topic")
        .isEqualTo(TOPIC);
    assertThat(
            mvc.post()
                .uri("/api/messages/threads/c1/replies")
                .with(patient("p1"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\" Thanks \"}"))
        .hasStatus(HttpStatus.CREATED)
        .bodyJson()
        .extractingPath("$.id")
        .isEqualTo("c2");
  }

  @Test
  void aPatientCannotResolveEvenTheirOwnConversation() {
    assertThat(mvc.post().uri("/api/messages/threads/c1/resolve").with(patient("p1")))
        .hasStatus(HttpStatus.FORBIDDEN);
    verify(messageService, never()).resolve(any(), anyString());
  }

  @Test
  void theCareTeamActsAsThePractitionerInTheToken() {
    when(messageService.resolve(DR_PATEL, "c1")).thenReturn(TONY_THREAD);
    when(messageService.unreadCount(DR_PATEL)).thenReturn(new UnreadCountResponse(3));
    when(messageService.listThreads(DR_PATEL, "open", "p1"))
        .thenReturn(new PageResponse<>(List.of(), 0));

    assertThat(mvc.post().uri("/api/messages/threads/c1/resolve").with(staff(Role.CLINICIAN)))
        .hasStatusOk();
    assertThat(mvc.get().uri("/api/messages/unread-count").with(staff(Role.CLINICIAN)))
        .hasStatusOk()
        .bodyJson()
        .isStrictlyEqualTo("{\"unreadCount\":3}");
    assertThat(
            mvc.get()
                .uri("/api/messages/threads?status=open&patientId=p1")
                .with(staff(Role.CLINICIAN)))
        .hasStatusOk()
        .bodyJson()
        .isStrictlyEqualTo("{\"items\":[],\"total\":0}");
  }

  @Test
  void frontDeskHasNoAccessToMessages() {
    assertThat(mvc.get().uri("/api/messages/threads/c1").with(staff(Role.FRONT_DESK)))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(mvc.get().uri("/api/messages/unread-count").with(staff(Role.FRONT_DESK)))
        .hasStatus(HttpStatus.FORBIDDEN);
  }

  @Test
  void rejectsBlankTooLongOrControlCharacterText() {
    String tooLong = "a".repeat(2001);
    for (String body :
        List.of(
            "{\"topic\":\"Hi\",\"text\":\"   \"}",
            "{\"topic\":\"Hi\",\"text\":\"" + tooLong + "\"}",
            "{\"topic\":\"" + "t".repeat(121) + "\",\"text\":\"Hi\"}",
            "{\"topic\":\" \",\"text\":\"Hi\"}",
            "{\"topic\":\"Hi\\nthere\",\"text\":\"Hi\"}",
            "{\"topic\":\"Hi\",\"text\":\"bell\\u0007\"}",
            "{\"patientId\":\"../Patient\",\"topic\":\"Hi\",\"text\":\"Hi\"}")) {
      assertThat(
              mvc.post()
                  .uri("/api/messages/threads")
                  .with(staff(Role.CLINICIAN))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body))
          .as(body)
          .hasStatus(HttpStatus.BAD_REQUEST);
    }
    verify(messageService, never()).startThread(any(), any());
  }

  @Test
  void acceptsTextAndTopicAtTheirLimitsAfterTrimming() {
    when(messageService.startThread(any(), any())).thenReturn(TONY_THREAD);

    assertThat(
            mvc.post()
                .uri("/api/messages/threads")
                .with(staff(Role.CLINICIAN))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"patientId\":\"p1\",\"topic\":\" "
                        + "t".repeat(120)
                        + " \",\"text\":\"  "
                        + "a".repeat(1994)
                        + "\\n\\tline  \"}"))
        .hasStatus(HttpStatus.CREATED);
    verify(messageService)
        .startThread(
            DR_PATEL, new NewThreadRequest("p1", "t".repeat(120), "a".repeat(1994) + "\n\tline"));
  }

  @Test
  void staffMustNameThePatient() {
    when(messageService.startThread(eq(DR_PATEL), any()))
        .thenThrow(new MessageRequestException("patientId is required"));

    assertThat(
            mvc.post()
                .uri("/api/messages/threads")
                .with(staff(Role.ADMIN))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"topic\":\"Hi\",\"text\":\"Hi\"}"))
        .hasStatus(HttpStatus.BAD_REQUEST)
        .bodyJson()
        .isStrictlyEqualTo("{\"status\":400,\"message\":\"patientId is required\"}");
  }

  @Test
  void aMissingClinicIsReportedAsUnavailable() {
    when(messageService.startThread(eq(TONY), any()))
        .thenThrow(new MessagingUnavailableException());

    assertThat(
            mvc.post()
                .uri("/api/messages/threads")
                .with(patient("p1"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"topic\":\"Hi\",\"text\":\"Hi\"}"))
        .hasStatus(HttpStatus.SERVICE_UNAVAILABLE)
        .bodyJson()
        .extractingPath("$.message")
        .isEqualTo("Messages to the care team cannot be sent because the clinic is not set up.");
  }

  @Test
  void rejectsAnUnknownStatusFilterAndMalformedIds() {
    assertThat(mvc.get().uri("/api/messages/threads?status=closed").with(staff(Role.CLINICIAN)))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(mvc.get().uri("/api/messages/threads/c1$x").with(staff(Role.CLINICIAN)))
        .hasStatus(HttpStatus.BAD_REQUEST);
  }

  @Test
  void aPatientTokenWithoutAPatientIdIsDenied() {
    assertThat(
            mvc.get()
                .uri("/api/messages/unread-count")
                .with(jwt().authorities(RolePermissions.authoritiesFor(List.of(Role.PATIENT)))))
        .hasStatus(HttpStatus.FORBIDDEN);
  }

  private static RequestPostProcessor patient(String patientId) {
    return jwt()
        .jwt(
            token ->
                token
                    .claim(JwtConfig.PATIENT_ID_CLAIM, patientId)
                    .claim("name", "p1".equals(patientId) ? "Tony Stark" : "Priya Nair"))
        .authorities(RolePermissions.authoritiesFor(List.of(Role.PATIENT)));
  }

  private static RequestPostProcessor staff(Role role) {
    return jwt()
        .jwt(
            token ->
                token.claim(JwtConfig.PRACTITIONER_ID_CLAIM, "pr1").claim("name", "Anika Patel"))
        .authorities(RolePermissions.authoritiesFor(List.of(role)));
  }
}
