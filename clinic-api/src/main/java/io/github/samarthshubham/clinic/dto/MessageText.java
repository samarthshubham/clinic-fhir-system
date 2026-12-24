package io.github.samarthshubham.clinic.dto;

final class MessageText {

  static final String PLAIN_TEXT = "[\\P{Cc}\\r\\n\\t]*";
  static final String PLAIN_TEXT_MESSAGE =
      "text must be plain text without control characters other than line breaks and tabs";

  private MessageText() {}

  static String trim(String value) {
    return value == null ? null : value.strip();
  }
}
