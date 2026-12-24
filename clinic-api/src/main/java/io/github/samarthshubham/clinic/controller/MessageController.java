package io.github.samarthshubham.clinic.controller;

import io.github.samarthshubham.clinic.config.JwtConfig;
import io.github.samarthshubham.clinic.dto.MessageActor;
import io.github.samarthshubham.clinic.dto.MessageResponse;
import io.github.samarthshubham.clinic.dto.MessageThreadResponse;
import io.github.samarthshubham.clinic.dto.MessageThreadSummary;
import io.github.samarthshubham.clinic.dto.NewThreadRequest;
import io.github.samarthshubham.clinic.dto.PageResponse;
import io.github.samarthshubham.clinic.dto.ReplyRequest;
import io.github.samarthshubham.clinic.dto.UnreadCountResponse;
import io.github.samarthshubham.clinic.security.PatientAccess;
import io.github.samarthshubham.clinic.service.MessageService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/messages")
public class MessageController {

  private static final String FHIR_ID = "[A-Za-z0-9.-]{1,64}";

  private final MessageService messageService;
  private final PatientAccess patientAccess;

  public MessageController(MessageService messageService, PatientAccess patientAccess) {
    this.messageService = messageService;
    this.patientAccess = patientAccess;
  }

  @PreAuthorize("hasAuthority('message:read') or @patientAccess.isPatient()")
  @GetMapping("/threads")
  public ResponseEntity<PageResponse<MessageThreadSummary>> listThreads(
      @RequestParam(required = false) @Pattern(regexp = "open|resolved") String status,
      @RequestParam(required = false) @Pattern(regexp = FHIR_ID) String patientId,
      @AuthenticationPrincipal Jwt jwt) {
    return ResponseEntity.ok(messageService.listThreads(actor(jwt), status, patientId));
  }

  @PreAuthorize("hasAuthority('message:read') or @patientAccess.ownsThread(#id)")
  @GetMapping("/threads/{id}")
  public ResponseEntity<MessageThreadResponse> getThread(
      @PathVariable @Pattern(regexp = FHIR_ID) String id, @AuthenticationPrincipal Jwt jwt) {
    return ResponseEntity.ok(messageService.openThread(actor(jwt), id));
  }

  @PreAuthorize("hasAuthority('message:write') or @patientAccess.isPatient()")
  @PostMapping("/threads")
  public ResponseEntity<MessageThreadResponse> startThread(
      @Valid @RequestBody NewThreadRequest request, @AuthenticationPrincipal Jwt jwt) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(messageService.startThread(actor(jwt), request));
  }

  @PreAuthorize("hasAuthority('message:write') or @patientAccess.ownsThread(#id)")
  @PostMapping("/threads/{id}/replies")
  public ResponseEntity<MessageResponse> reply(
      @PathVariable @Pattern(regexp = FHIR_ID) String id,
      @Valid @RequestBody ReplyRequest request,
      @AuthenticationPrincipal Jwt jwt) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(messageService.reply(actor(jwt), id, request));
  }

  @PreAuthorize("hasAuthority('message:read') or @patientAccess.ownsThread(#id)")
  @PostMapping("/threads/{id}/read")
  public ResponseEntity<MessageThreadResponse> markRead(
      @PathVariable @Pattern(regexp = FHIR_ID) String id, @AuthenticationPrincipal Jwt jwt) {
    return ResponseEntity.ok(messageService.openThread(actor(jwt), id));
  }

  @PreAuthorize("hasAuthority('message:write')")
  @PostMapping("/threads/{id}/resolve")
  public ResponseEntity<MessageThreadResponse> resolve(
      @PathVariable @Pattern(regexp = FHIR_ID) String id, @AuthenticationPrincipal Jwt jwt) {
    return ResponseEntity.ok(messageService.resolve(actor(jwt), id));
  }

  @PreAuthorize("hasAuthority('message:read') or @patientAccess.isPatient()")
  @GetMapping("/unread-count")
  public ResponseEntity<UnreadCountResponse> unreadCount(@AuthenticationPrincipal Jwt jwt) {
    return ResponseEntity.ok(messageService.unreadCount(actor(jwt)));
  }

  private MessageActor actor(Jwt jwt) {
    String name = jwt == null ? null : jwt.getClaimAsString("name");
    if (patientAccess.isPatient()) {
      String patientId = patientAccess.currentPatientId();
      if (patientId == null) {
        throw new AccessDeniedException("The access token does not name a patient");
      }
      return MessageActor.patient(patientId, name);
    }
    return MessageActor.careTeam(
        jwt == null ? null : jwt.getClaimAsString(JwtConfig.PRACTITIONER_ID_CLAIM), name);
  }
}
