package io.github.samarthshubham.clinic.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ReplyRequest(
    @NotBlank(message = "text must not be blank")
        @Size(max = 2000, message = "text must be at most 2000 characters")
        @Pattern(regexp = MessageText.PLAIN_TEXT, message = MessageText.PLAIN_TEXT_MESSAGE)
        String text) {

  public ReplyRequest {
    text = MessageText.trim(text);
  }
}
