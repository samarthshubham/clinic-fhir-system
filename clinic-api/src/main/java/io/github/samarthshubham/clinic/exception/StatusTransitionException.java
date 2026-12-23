package io.github.samarthshubham.clinic.exception;

public class StatusTransitionException extends RuntimeException {

  public StatusTransitionException(String from, String to) {
    super("An appointment can't move from '" + from + "' to '" + to + "'");
  }
}
