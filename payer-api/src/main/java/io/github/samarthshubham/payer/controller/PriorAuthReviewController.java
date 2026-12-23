package io.github.samarthshubham.payer.controller;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.github.samarthshubham.payer.dto.AttachmentContent;
import io.github.samarthshubham.payer.dto.PriorAuthDecisionRequest;
import io.github.samarthshubham.payer.dto.PriorAuthReviewResponse;
import io.github.samarthshubham.payer.service.PriorAuthReviewService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/prior-auths/{claimId}")
public class PriorAuthReviewController {

  private final PriorAuthReviewService service;

  public PriorAuthReviewController(PriorAuthReviewService service) {
    this.service = service;
  }

  @GetMapping
  @PreAuthorize("hasAuthority('priorauth:read')")
  public PriorAuthReviewResponse review(
      @PathVariable @Pattern(regexp = "[A-Za-z0-9.-]{1,64}") String claimId) {
    return service.review(claimId);
  }

  @GetMapping("/attachments/{index}")
  @PreAuthorize("hasAuthority('priorauth:read')")
  public ResponseEntity<byte[]> attachment(
      @PathVariable @Pattern(regexp = "[A-Za-z0-9.-]{1,64}") String claimId,
      @PathVariable int index) {
    AttachmentContent content = service.attachment(claimId, index);
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(content.contentType()))
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment()
                .filename(content.title() == null ? "attachment" : content.title(), UTF_8)
                .build()
                .toString())
        .body(content.data());
  }

  @PostMapping("/document-request")
  @PreAuthorize("hasAuthority('priorauth:decide')")
  public PriorAuthReviewResponse requestDocuments(
      @PathVariable @Pattern(regexp = "[A-Za-z0-9.-]{1,64}") String claimId) {
    return service.requestDocuments(claimId);
  }

  @PostMapping("/decision")
  @PreAuthorize("hasAuthority('priorauth:decide')")
  public PriorAuthReviewResponse decide(
      @PathVariable @Pattern(regexp = "[A-Za-z0-9.-]{1,64}") String claimId,
      @Valid @RequestBody PriorAuthDecisionRequest request,
      Authentication reviewer) {
    return service.decide(claimId, request, reviewer.getName());
  }
}
