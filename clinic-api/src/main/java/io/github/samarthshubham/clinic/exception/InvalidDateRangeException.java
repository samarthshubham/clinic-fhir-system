package io.github.samarthshubham.clinic.exception;

public class InvalidDateRangeException extends RuntimeException {

  public InvalidDateRangeException(int maxDays) {
    super("'to' must be on or after 'from', within " + maxDays + " days");
  }
}
