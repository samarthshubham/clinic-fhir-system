package io.github.samarthshubham.clinic.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record CdexAttachmentRequest(
    @NotNull @Size(min = 1, max = 10) List<@Valid @NotNull Selection> documents) {

  public record Selection(
      @NotNull CdexDocument.Kind kind,
      @NotNull @jakarta.validation.constraints.Pattern(regexp = "[A-Za-z0-9.-]{1,64}") String id) {}
}
