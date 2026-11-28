package io.github.samarthshubham.clinic.exception;

public class FormularyUnavailableException extends RuntimeException {

  public FormularyUnavailableException() {
    super("The payer formulary could not be checked");
  }
}
