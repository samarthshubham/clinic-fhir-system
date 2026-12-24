package io.github.samarthshubham.clinic.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record NewThreadRequest(
    @Pattern(
            regexp = "[A-Za-z0-9.-]{1,64}",
            message = "patientId must be a FHIR id (letters, digits, '.' and '-')")
        String patientId,
    @NotBlank(message = "topic must not be blank")
        @Size(max = 120, message = "topic must be at most 120 characters")
        @Pattern(regexp = "\\P{Cc}*", message = "topic must be a single line of plain text")
        String topic,
    @NotBlank(message = "text must not be blank")
        @Size(max = 2000, message = "text must be at most 2000 characters")
        @Pattern(regexp = MessageText.PLAIN_TEXT, message = MessageText.PLAIN_TEXT_MESSAGE)
        String text) {

  public NewThreadRequest {
    topic = MessageText.trim(topic);
    text = MessageText.trim(text);
  }
}
