package io.github.samarthshubham.clinic.exception;

public class InsuranceUnavailableException extends RuntimeException {
  public InsuranceUnavailableException() {
    super("Insurance details are temporarily unavailable. Try again later.");
  }
}
