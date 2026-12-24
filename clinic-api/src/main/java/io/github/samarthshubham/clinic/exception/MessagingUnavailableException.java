package io.github.samarthshubham.clinic.exception;

public class MessagingUnavailableException extends RuntimeException {

  public MessagingUnavailableException() {
    super("Messages to the care team cannot be sent because the clinic is not set up.");
  }
}
