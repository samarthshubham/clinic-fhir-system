package io.github.samarthshubham.clinic.controller;

import io.github.samarthshubham.clinic.dto.FormularyResponse;
import io.github.samarthshubham.clinic.service.FormularyService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/formulary")
public class FormularyController {

  private final FormularyService formulary;

  public FormularyController(FormularyService formulary) {
    this.formulary = formulary;
  }

  @PreAuthorize("hasAuthority('medication:write')")
  @GetMapping
  public FormularyResponse search(
      @RequestParam @Pattern(regexp = "[A-Za-z0-9.-]{1,64}") String patientId,
      @RequestParam @NotBlank @Size(max = 120) String drugName) {
    return formulary.search(patientId, drugName.strip());
  }
}
