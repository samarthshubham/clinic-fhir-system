package io.github.samarthshubham.clinic.controller;

import io.github.samarthshubham.clinic.dto.CdexAttachmentRequest;
import io.github.samarthshubham.clinic.dto.CdexDocument;
import io.github.samarthshubham.clinic.service.pas.CdexAttachmentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/alerts/{alertId}/documents")
public class CdexAttachmentController {
  private final CdexAttachmentService attachments;

  public CdexAttachmentController(CdexAttachmentService attachments) {
    this.attachments = attachments;
  }

  @GetMapping
  @PreAuthorize("hasAuthority('priorauth:write')")
  public List<CdexDocument> choices(
      @PathVariable @Pattern(regexp = "[A-Za-z0-9.-]{1,64}") String alertId) {
    return attachments.choices(alertId);
  }

  @PostMapping
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @PreAuthorize("hasAuthority('priorauth:write')")
  public void submit(
      @PathVariable @Pattern(regexp = "[A-Za-z0-9.-]{1,64}") String alertId,
      @Valid @RequestBody CdexAttachmentRequest request) {
    attachments.submit(alertId, request);
  }
}
