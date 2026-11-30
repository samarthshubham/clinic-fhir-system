package io.github.samarthshubham.clinic.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record CdexDocument(
    @NotNull Kind kind,
    @NotBlank @Pattern(regexp = "[A-Za-z0-9.-]{1,64}") String id,
    String title) {

  public enum Kind {
    REPORT,
    NOTE
  }
}
