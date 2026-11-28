package io.github.samarthshubham.payer.controller;

import io.github.samarthshubham.payer.dto.PriorAuthMetricsResponse;
import io.github.samarthshubham.payer.service.PriorAuthMetricsService;
import jakarta.validation.constraints.Pattern;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PriorAuthMetricsController {

  private final PriorAuthMetricsService service;

  public PriorAuthMetricsController(PriorAuthMetricsService service) {
    this.service = service;
  }

  @GetMapping("/api/metrics/prior-auth")
  @PreAuthorize("hasAuthority('priorauth:read')")
  public PriorAuthMetricsResponse report(
      @RequestParam(defaultValue = "30d") @Pattern(regexp = "7d|30d|90d") String period) {
    return service.report(period);
  }
}
