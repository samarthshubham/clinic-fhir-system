package io.github.samarthshubham.clinic.controller;

import io.github.samarthshubham.clinic.client.ProviderExportClient;
import io.github.samarthshubham.clinic.dto.ProviderImportResult;
import io.github.samarthshubham.clinic.dto.ProviderImportStarted;
import io.github.samarthshubham.clinic.service.pdex.ProviderImportService;
import jakarta.validation.constraints.Pattern;
import java.security.Principal;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/provider-imports")
public class ProviderImportController {
  private final ProviderImportService imports;

  public ProviderImportController(ProviderImportService imports) {
    this.imports = imports;
  }

  @PostMapping
  @PreAuthorize("hasAuthority('provider-import:write')")
  public ResponseEntity<ProviderImportStarted> start() {
    return ResponseEntity.accepted().body(new ProviderImportStarted(imports.start()));
  }

  @PostMapping("/{job}/poll")
  @PreAuthorize("hasAuthority('provider-import:write')")
  public ResponseEntity<ProviderImportResult> poll(
      @PathVariable @Pattern(regexp = ProviderExportClient.JOB_PATTERN) String job,
      Principal actor) {
    var result = imports.poll(job, actor.getName());
    if (result.retryAfterSeconds() == null) {
      return ResponseEntity.ok(result);
    }
    return ResponseEntity.accepted().body(result);
  }
}
