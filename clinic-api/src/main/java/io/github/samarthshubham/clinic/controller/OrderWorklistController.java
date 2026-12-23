package io.github.samarthshubham.clinic.controller;

import io.github.samarthshubham.clinic.dto.OrderWorklistResponse;
import io.github.samarthshubham.clinic.service.OrderWorklistService;
import jakarta.validation.constraints.Pattern;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders")
public class OrderWorklistController {

  private final OrderWorklistService worklist;

  public OrderWorklistController(OrderWorklistService worklist) {
    this.worklist = worklist;
  }

  @GetMapping("/worklist")
  @PreAuthorize("hasAuthority('clinical:read') and hasAuthority('priorauth:read')")
  public OrderWorklistResponse worklist(
      @RequestParam(defaultValue = "needs-action")
          @Pattern(
              regexp = "needs-action|awaiting-payer|open|completed",
              message = "must be needs-action, awaiting-payer, open or completed")
          String view) {
    return worklist.worklist(view);
  }
}
