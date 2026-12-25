package io.github.samarthshubham.clinic.controller;

import io.github.samarthshubham.clinic.config.JwtConfig;
import io.github.samarthshubham.clinic.dto.AppointmentRequest;
import io.github.samarthshubham.clinic.dto.AppointmentResponse;
import io.github.samarthshubham.clinic.dto.AppointmentStatusRequest;
import io.github.samarthshubham.clinic.dto.PageResponse;
import io.github.samarthshubham.clinic.dto.ScheduledAppointment;
import io.github.samarthshubham.clinic.service.AppointmentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
@RequestMapping("/api/appointments")
public class AppointmentController {

  private final AppointmentService appointmentService;

  public AppointmentController(AppointmentService appointmentService) {
    this.appointmentService = appointmentService;
  }

  @PreAuthorize("hasAuthority('appointment:write')")
  @PostMapping
  public ResponseEntity<AppointmentResponse> createAppointment(
      @Valid @RequestBody AppointmentRequest request, @AuthenticationPrincipal Jwt jwt) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(appointmentService.createAppointment(request, JwtConfig.practitionerId(jwt)));
  }

  @PreAuthorize("hasAuthority('appointment:read') or @patientAccess.isSelf(#patientId)")
  @GetMapping(params = "!from")
  public ResponseEntity<PageResponse<AppointmentResponse>> getAppointmentsForPatient(
      @RequestParam @NotBlank String patientId) {
    return ResponseEntity.ok(appointmentService.getAppointmentsForPatient(patientId));
  }

  @PreAuthorize("hasAuthority('appointment:read')")
  @GetMapping(params = "from")
  public ResponseEntity<PageResponse<ScheduledAppointment>> getSchedule(
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) @Pattern(regexp = "[A-Za-z0-9.-]{1,64}")
          String practitionerId) {
    return ResponseEntity.ok(appointmentService.getSchedule(from, to, practitionerId));
  }

  @PreAuthorize("hasAuthority('appointment:write')")
  @PostMapping("/{id}/status")
  public ResponseEntity<AppointmentResponse> changeStatus(
      @PathVariable @Pattern(regexp = "[A-Za-z0-9.-]{1,64}") String id,
      @Valid @RequestBody AppointmentStatusRequest request) {
    return ResponseEntity.ok(appointmentService.changeStatus(id, request.status()));
  }
}
