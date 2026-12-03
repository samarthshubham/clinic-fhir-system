package io.github.samarthshubham.clinic.controller;

import io.github.samarthshubham.clinic.dto.InsuranceResponse;
import io.github.samarthshubham.clinic.service.InsuranceService;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class InsuranceController {
  private final InsuranceService insuranceService;

  public InsuranceController(InsuranceService insuranceService) {
    this.insuranceService = insuranceService;
  }

  @PreAuthorize("@patientAccess.isSelf(#id)")
  @GetMapping("/api/patients/{id}/insurance")
  public ResponseEntity<InsuranceResponse> get(@PathVariable @NotBlank String id) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(insuranceService.get(id));
  }
}
