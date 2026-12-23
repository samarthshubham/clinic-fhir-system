package io.github.samarthshubham.clinic.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/** {@code signed} confirms the clinician signs the form when it completes one that needs it. */
public record DocumentationRequest(
    @NotNull List<@Valid @NotNull DocumentationItemAnswers> answers, Boolean signed) {

  public DocumentationRequest(List<DocumentationItemAnswers> answers) {
    this(answers, null);
  }
}
